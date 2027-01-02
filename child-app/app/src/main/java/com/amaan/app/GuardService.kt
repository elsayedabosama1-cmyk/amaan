package com.amaan.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs only on the monitored phone, with its knowledge: a permanent notification stays up the
 * whole time this is active, and it can be turned off from the app's own settings at any time on
 * this device. It never deletes or moves anything.
 *
 * Commands arrive over the relay (a signed socket, with polling as the fallback) and every reply
 * goes back through [RemoteTransport]. Nothing is stored on the phone except the settings above.
 */
class GuardService : LifecycleService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var beaconJob: Job? = null
    private var client: RelayClient? = null
    private var channel: CommandChannel? = null
    private var permissionReported = false
    private var notification: Notification? = null
    private var foregroundTypes = 0

    /** How many things need the camera right now; the foreground type follows this number. */
    private val cameraUsers = AtomicInteger(0)

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("amaan_guard", "أمان", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("amaan_alert", "أمان - تنبيهات", NotificationManager.IMPORTANCE_HIGH))

        // Nothing runs without an acceptance that is still current — including the channel: a phone
        // whose owner has not accepted this wording does not talk to the relay at all.
        if (Settings(this).paired && ConsentStore(this).isActive) startChannel()
    }

    /** Opens the command socket and the polling fallback. Safe to call twice. */
    private fun startChannel() {
        if (channel != null) return
        val settings = Settings(this)
        if (!settings.paired) return
        val relay = RelayClient(this, settings)
        client = relay
        TransportHolder.current = RelayTransport(relay)
        channel = CommandChannel(
            ctx = this,
            client = relay,
            onCommand = { command, commandId -> execute(command, commandId) },
            onRevoked = { onRevokedByParent() },
        ).also { it.start() }
        scope.launch { reportProtectionLevel(settings) }
    }

    /**
     * Asks the system to block uninstall when this app owns the device, and tells the parent which
     * level of protection the phone really has - once per change, and never as a claim it cannot
     * back: an administrator that can be switched off is reported as exactly that.
     */
    private suspend fun reportProtectionLevel(settings: Settings) {
        val level = DeviceOwner.level(this)
        if (level == DeviceOwner.Level.OWNER) DeviceOwner.blockUninstall(this)
        if (settings.lastProtectionLevel == level.name) return
        settings.lastProtectionLevel = level.name
        TransportHolder.current.sendAlert("protection_level", DeviceOwner.statusText(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Nothing runs on a phone where the person has not accepted the disclosure — and a stop for
        // that reason is a stop of everything. The wording was bumped to 2.0, so an upgrade turns
        // every existing acceptance stale; without this, the geofence registration and the block
        // monitor would have kept running on a phone whose owner had not accepted the new text.
        if (!ConsentStore(this).isActive) {
            Protection.stopAll(
                this,
                "الحماية اتوقفت: نص الموافقة اتغير ولسه محدش وافق عليه على فون ${Settings(this).childName}",
            )
            return START_NOT_STICKY
        }

        val settings = Settings(this)
        val name = settings.childName

        // No visible notification, no tracking. The permanent notice is the only thing on screen that
        // says this phone is monitored, so a refused notification permission, or the app's
        // notifications switched off, ends protection instead of running it invisibly. The parent is
        // told the phone is not protected instead of seeing a device that looks online.
        if (!Notify.allowed(this)) {
            pauseNotice("الحماية اتوقفت مؤقتًا: إشعارات أمان مقفولة على فون $name — من غير إشعار ظاهر مفيش تتبع")
            Protection.stopAll(this, "إشعارات أمان مقفولة على فون $name — مفيش تتبع")
            stopSelf()
            return START_NOT_STICKY
        }

        // Tapping the permanent notice opens the app: the person on this phone can always see what is
        // running and turn it off, and a notice that opens nothing hides that.
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, "amaan_guard")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("أمان شغال")
            .setContentText("$name عارفة إن الجهاز ده متابَع من والدها: الموقع والحالة بيتبعتوا لوالدك حسب الإعدادات (افتراضيًا كل ٣٠ دقيقة)، والصور وقت الطلب بس")
            .setContentIntent(open)
            .setOngoing(true)
            .build()

        // Android 15 refuses a dataSync foreground service started from a BOOT_COMPLETED receiver,
        // and caps dataSync at six hours in twenty-four, after which the system stops the service
        // through onTimeout. Either one ends protection silently, so this is a location service now:
        // location has no time cap, and it may start from a boot or alarm broadcast because this app
        // holds ACCESS_BACKGROUND_LOCATION. The camera type is added only while a capture or a
        // stream is actually running (withCameraType / holdCameraForStream).
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION) && !granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            // Without a location permission there is no foreground type this app may legally hold,
            // so the service cannot stay up. Say it out loud instead of going quiet, but only every
            // few hours: the watchdog restarts this service on its own interval, and an unthrottled
            // notice would become a notification and a server event every fifteen minutes.
            pauseNotice("الحماية اتوقفت مؤقتًا: إذن الموقع مش ممنوح على فون $name")
            stopSelf()
            return START_NOT_STICKY
        }
        notification = notif
        if (!raiseForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)) {
            // startForeground was refused (a background start the platform will not allow, or a
            // permission the type needs and does not have). A service that never reaches the
            // foreground is killed within seconds and the watchdog would repeat that for ever, so
            // stop cleanly and say why instead of leaving the process to be killed in a loop.
            pauseNotice("الحماية اتوقفت مؤقتًا: أندرويد رفض تشغيل خدمة الحماية على فون $name")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!settings.paired) {
            alert("الجهاز لسه مش مربوط. اربطيه من شاشة التطبيق الأول.")
            stopSelf()
            return START_NOT_STICKY
        }

        // Pairing can happen after this service was created, so make sure the channel is up.
        startChannel()

        // A guard that comes back after a gap was stopped by something that did not ask: a force
        // stop, an OEM battery cleaner, a crash. Saying so now is one event; waiting for the relay's
        // ninety-minute window is the same ninety minutes a switched-off phone produces.
        val alive = settings.lastAliveAt
        val nowAlive = System.currentTimeMillis()
        if (GuardDowntime.wasDown(alive, nowAlive, expectedAlive = settings.paired && settings.guardOn)) {
            val message = GuardDowntime.message(name, nowAlive - alive)
            scope.launch { runCatching { TransportHolder.current.sendAlert("protection_restarted", message) } }
        }
        settings.lastAliveAt = nowAlive
        settings.guardRunning = true

        // Anything the phone could not send while it was offline (a stop notice, for one) goes out now.
        StopReporter.flush(this)
        PhotoRetry.flush(this)
        BlockReporter.flush(this)

        // First contact right after pairing: the parent should see this phone immediately, not
        // after the next beacon interval.
        if (settings.paired) {
            GuardWatchdog.schedule(this)
            // The parent picks blocked apps from this list, so it goes up as soon as there is a
            // channel; and any block still in force comes back before anything else runs.
            scope.launch { AppListReporter.uploadIfNeeded(this@GuardService) }
            if (!AppBlockStore(this).isEmpty()) BlockService.start(this)
            scope.launch {
                runCatching { TransportHolder.current.sendStatus(DeviceStatus.read(this@GuardService)) }
                if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    runCatching { LocationTools.current(this@GuardService)?.let { TransportHolder.current.sendLocation(it) } }
                }
            }
        }

        // A pulled permission is the quietest way protection dies, so the parent hears about it.
        if (!permissionReported) {
            permissionReported = true
            if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                alert("إذن الموقع مش ممنوح — أوامر الموقع هترجع بخطأ لحد ما تسمحي بيه.")
                scope.launch { TransportHolder.current.sendAlert("permission_missing", "إذن الموقع مش ممنوح على فون ${settings.childName}") }
            } else if (!granted(Manifest.permission.CAMERA)) {
                scope.launch { TransportHolder.current.sendAlert("permission_missing", "إذن الكاميرا مش ممنوح على فون ${settings.childName}") }
            }
        }

        if (settings.geofenceArmed && settings.geofenceRadius > 0f) {
            GeofenceTools.arm(this, settings.geofenceLat.toDouble(), settings.geofenceLng.toDouble(), settings.geofenceRadius) {}
        }
        if (beaconJob?.isActive != true) beaconJob = scope.launch { beacon() }
        return START_STICKY
    }

    override fun onDestroy() {
        Settings(this).guardRunning = false
        channel?.stop()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Swiping the app out of recents must not stop protection. With stopWithTask="false" in the
     * manifest the service keeps running, and START_STICKY brings it back if the system kills it.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
    }

    /**
     * Holds the foreground types this service currently runs with. Changing them means calling
     * startForeground again with the same notification, which is the only way a service may add or
     * drop a type.
     */
    /** True only when the service actually reached the foreground with [types]. */
    private fun raiseForeground(types: Int): Boolean {
        foregroundTypes = types
        val notif = notification ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(11, notif, types) else startForeground(11, notif)
            true
        }.getOrDefault(false)
    }

    /**
     * The camera type is held while at least one thing needs the camera, and dropped when the last
     * one is done. A counter rather than a plain add/remove, because commands run concurrently (the
     * channel launches each one in its own coroutine): a capture finishing while a stream is running
     * must not take the camera type away from the stream.
     */
    private fun holdCamera() {
        if (cameraUsers.incrementAndGet() == 1 && granted(Manifest.permission.CAMERA)) {
            raiseForeground(foregroundTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        }
    }

    private fun releaseCamera() {
        if (cameraUsers.decrementAndGet() <= 0) {
            cameraUsers.set(0)
            raiseForeground(foregroundTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA.inv())
        }
    }

    /** A capture: the camera type is held for exactly as long as the block runs. */
    private suspend fun <T> withCameraType(block: suspend () -> T): T {
        holdCamera()
        return try {
            block()
        } finally {
            releaseCamera()
        }
    }

    /** A stream outlives the command that started it, so its hold is released when the stream ends. */
    private fun holdCameraForStream() {
        holdCamera()
        scope.launch {
            while (Streamer.isRunning) delay(1_000)
            releaseCamera()
        }
    }

    /**
     * Android 14 and 15 call this when the system stops a foreground service that ran past a
     * platform limit. Ignoring it is how protection disappears without a word, so the service stops
     * itself cleanly, tells the parent, and re-arms the watchdog that brings it back.
     */
    override fun onTimeout(startId: Int) = onForegroundTimeout()

    override fun onTimeout(startId: Int, fgsType: Int) = onForegroundTimeout()

    private fun onForegroundTimeout() {
        pauseNotice("الحماية اتوقفت مؤقتًا على فون ${Settings(this).childName}: النظام وقّف الخدمة، وهترجع لوحدها.")
        GuardWatchdog.schedule(this)
        stopSelf()
    }

    private companion object {
        /** Fixed, so a repeated "protection paused" notice replaces the last one instead of stacking. */
        const val ALERT_ID = 4242

        /** At most one pause notice every six hours, however often the service is restarted. */
        const val PAUSE_NOTICE_GAP_MS = 6 * 60 * 60 * 1000L
    }

    /**
     * [id] below zero means a fresh notification every time (two different alerts should both stay
     * visible); a fixed id means the next one replaces the previous, which is what a repeating
     * "protection paused" notice needs.
     */
    private fun alert(text: String, id: Int = -1) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(if (id >= 0) id else (0..100000).random(), NotificationCompat.Builder(this, "amaan_alert")
            .setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("أمان").setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build())
    }

    /**
     * One notice per [PAUSE_NOTICE_GAP_MS] at most, on the fixed [ALERT_ID] so repeated pauses
     * replace each other instead of stacking, and reported through the queue that survives being
     * offline. Every path that stops protection on purpose goes through here.
     */
    private fun pauseNotice(message: String) {
        val now = System.currentTimeMillis()
        val settings = Settings(this)
        if (now - settings.lastPauseNotice < PAUSE_NOTICE_GAP_MS) return
        settings.lastPauseNotice = now
        settings.notice = message
        runCatching { StopReporter.report(this, message) }
        alert(message, ALERT_ID)
    }

    private suspend fun beacon() {
        while (currentCoroutineContext().isActive) {
            val settings = Settings(this)
            val minutes = settings.beaconMinutes
            if (minutes <= 0) {
                delay(60_000)
                continue
            }
            delay(minutes * 60_000L)
            settings.lastAliveAt = System.currentTimeMillis()
            if (!settings.paired) continue
            TransportHolder.current.sendStatus(DeviceStatus.read(this))
            LocationTools.current(this)?.let { TransportHolder.current.sendLocation(it) }
            // The same interval retries anything the network refused earlier: a state report that
            // could not be sent, and the app list. Neither is lost while the phone is offline.
            runCatching { BlockReporter.flush(this@GuardService) }
            runCatching { AppListReporter.uploadIfNeeded(this@GuardService) }
        }
    }

    /** The parent revoked this device from their app. Nothing on this phone can do it alone. */
    private fun onRevokedByParent() {
        val settings = Settings(this)
        settings.unpair()
        settings.guardOn = false
        settings.notice = "اتلغى الربط من تطبيق والدك"
        stopSelf()
    }

    /**
     * The one place a command is carried out.
     *
     * Returns what the relay should be told about it: a plain [CommandOutcome] for the commands
     * that were always fire-and-forget, and a block/unblock state for the two new ones.
     */
    suspend fun execute(command: Command, commandId: String = ""): CommandOutcome {
        // The acceptance is re-read at the moment the command runs, not only when the service started:
        // a withdrawn acceptance has to stop the very next command, including one that arrived while
        // the service was already winding down.
        if (!ConsentStore(this).isActive) {
            val why = "الموافقة على الإفصاح مش سارية على فون ${Settings(this).childName} — الأمر مردش عليه"
            runCatching { TransportHolder.current.sendAlert("consent_required", why) }
            throw IgnoredCommand(why)
        }
        val settings = Settings(this)
        when (command) {
            is Command.Status -> TransportHolder.current.sendStatus(DeviceStatus.read(this))

            is Command.Location -> {
                val loc = LocationTools.current(this)
                if (loc != null) TransportHolder.current.sendLocation(loc)
                else TransportHolder.current.sendAlert("error", "تعذر تحديد موقع ${settings.childName} دلوقتي.")
            }

            is Command.Stream -> {
                if (!command.on) {
                    Streamer.stop()
                    TransportHolder.current.sendAlert("stream", "البث اتوقف.")
                } else if (!settings.streamAllowed) {
                    TransportHolder.current.sendAlert("stream_blocked", "البث مقفول من إعدادات الفون — مردش.")
                    throw IgnoredCommand("بث الكاميرا مقفول من إعدادات الفون")
                } else if (!Streamer.start(this, this, front = true)) {
                    throw IgnoredCommand("بث الكاميرا شغال دلوقتي — استنى يخلص أو وقّفه")
                } else {
                    holdCameraForStream()
                    alert("📹 بث الكاميرا شغال دلوقتي")
                    TransportHolder.current.sendAlert("stream", "بدأ بث الكاميرا (٣٠ ثانية).")
                }
            }

            is Command.Photo -> {
                if (Streamer.isRunning) throw IgnoredCommand("بث الكاميرا شغال دلوقتي — استنى يخلص أو وقّفه")
                // A camera the parent can open without this phone agreeing is not acceptable. Until
                // the phone's own approve/decline path ships, photo requests stay off by default and
                // the parent is told why instead of the phone silently taking a picture.
                if (!settings.photoRequestsAllowed) {
                    runCatching {
                        TransportHolder.current.sendAlert(
                            "photo_blocked",
                            "طلب صورة وصل لفون ${settings.childName} بس الكاميرا مقفولة من إعدادات الفون — مردش عليه.",
                        )
                    }
                    throw IgnoredCommand("طلبات الصور مقفولة من إعدادات الفون")
                }
                // No visible notification, no photo. Android shows the notice from this app, so a
                // refused permission or a switched-off channel means there is nothing on screen
                // saying a picture is being taken — and then there is no picture.
                val blocked = Notify.captureBlockedReason(this)
                if (blocked != null) {
                    val why = ProtectionCheck.captureBlockedText(blocked)
                    runCatching { TransportHolder.current.sendAlert("capture_blocked", why) }
                    throw IgnoredCommand(why)
                }
                alert("📸 بيتم التقاط صورة دلوقتي لأن والدك طلبها")
                val file = withCameraType { CameraTools.capture(this, this, command.front) }
                if (file != null) {
                    val kind = if (command.front) "front" else "back"
                    val delivered = TransportHolder.current.sendPhoto(file, kind)
                    if (!delivered) {
                        val code = RelayTransport.lastCode
                        // A full quota is not something retrying can fix: the space only frees up
                        // when the parent opens the stored photos. Drop the capture instead of
                        // leaving it in the retry queue for ever, and say the real reason.
                        if (code == 413) {
                            file.delete()
                            runCatching {
                                TransportHolder.current.sendAlert(
                                    "photo_failed",
                                    "مساحة الصور خلصت. ولي الأمر لازم يفتح الصور المستلمة عشان المساحة تتحرر.",
                                )
                            }
                            throw IllegalStateException("photo quota full: code 413")
                        }
                        // Keep the capture and try again when the channel is back, and tell the
                        // parent the actual reason instead of letting the command look successful.
                        PhotoRetry.keep(this, file, kind)
                        runCatching {
                            TransportHolder.current.sendAlert(
                                "photo_failed",
                                "الصورة اتلقطت بس الرفع فشل (كود $code). هحاول تاني لما الشبكة ترجع.",
                            )
                        }
                        throw IllegalStateException("photo upload failed: code $code")
                    }
                    file.delete()
                } else {
                    val why = CameraTools.lastError.ifBlank { "سبب غير معروف" }
                    TransportHolder.current.sendAlert("error", "الكاميرا مش راضية تصور: $why")
                }
            }

            is Command.SetZone -> {
                val centre = if (command.lat != 0.0 || command.lon != 0.0) {
                    android.location.Location("relay").apply { latitude = command.lat; longitude = command.lon }
                } else {
                    LocationTools.current(this)
                }
                if (centre == null) {
                    TransportHolder.current.sendAlert("error", "محتاج أعرف موقعها الحالي الأول عشان أحدد النطاق.")
                    return CommandOutcome(ok = false, reason = "no_location")
                }
                settings.geofenceLat = centre.latitude.toFloat()
                settings.geofenceLng = centre.longitude.toFloat()
                settings.geofenceRadius = command.radiusMeters
                settings.geofenceArmed = true
                GeofenceTools.arm(this, centre.latitude, centre.longitude, command.radiusMeters) { ok ->
                    val transport = TransportHolder.current
                    scope.launch {
                        if (ok) transport.sendAlert("zone_set", "تم تحديد نطاق أمان ${command.radiusMeters.toInt()} متر حوالين مكانها دلوقتي.")
                        else transport.sendAlert("error", "حصلت مشكلة في تحديد النطاق، جرب تاني.")
                    }
                }
            }

            is Command.ClearZone -> {
                settings.geofenceArmed = false
                GeofenceTools.disarm(this) { scope.launch { TransportHolder.current.sendAlert("zone_cleared", "اتشال النطاق الجغرافي.") } }
            }

            is Command.Help -> TransportHolder.current.sendAlert("help", Router.HELP_TEXT)

            is Command.StopGuard -> {
                // A stop is a stop of everything, not of this service: the geofence registration,
                // the block monitor and the watchdog alarm all live outside it and would otherwise
                // keep reporting after protection was switched off.
                settings.notice = "الحماية اتوقفت بموافقة والدك"
                // Acked here, before the service that owns the channel is asked to stop.
                runCatching { client?.ack(commandId, executed = true) }
                runCatching {
                    TransportHolder.current.sendAlert(
                        "protection_off",
                        "الحماية اتوقفت بموافقة والدك على فون ${settings.childName}",
                    )
                }
                Protection.stopAll(
                    this,
                    "الحماية اتوقفت بموافقة والدك على فون ${settings.childName}",
                    notifyParent = false,
                )
            }

            is Command.Block -> return applyBlock(command, commandId)
            is Command.Unblock -> return applyUnblock(command, commandId)
        }
        return CommandOutcome()
    }

    /**
     * A block: confirm it arrived, check this phone can really do it, store it and start the
     * monitor. A missing permission is reported as a failure with the reason the parent sees,
     * never as a block that looks active and is not.
     */
    private suspend fun applyBlock(command: Command.Block, commandId: String): CommandOutcome {
        runCatching { client?.reportState(commandId, "received") }
        val settings = Settings(this)
        if (command.pkg.isBlank()) return CommandOutcome(state = "failed", reason = "bad_package", ok = false)

        // A block that arrives after its own end time is not carried out at all: the parent asked
        // for a window that has already closed.
        if (command.until != 0L && command.until <= System.currentTimeMillis()) {
            return CommandOutcome(state = "failed", reason = "until_passed", ok = false)
        }
        // The phone, the emergency path, the launcher and Amaan itself are never blocked, whatever
        // the relay let through.
        if (ProtectedApps.isProtected(this, command.pkg)) {
            runCatching {
                TransportHolder.current.sendAlert("block_refused", "طلب حجب تطبيق محمي اترفض على فون ${settings.childName}")
            }
            return CommandOutcome(state = "failed", reason = "protected_package", ok = false)
        }

        if (!AppBlockPermissions.usageAccess(this)) {
            runCatching {
                TransportHolder.current.sendAlert("block_failed", "صلاحية الاستخدام مش ممنوحة على فون ${settings.childName}")
            }
            return CommandOutcome(state = "failed", reason = "no_usage_access", ok = false)
        }
        if (!AppBlockPermissions.canDrawOverlays(this)) {
            runCatching {
                TransportHolder.current.sendAlert("block_failed", "صلاحية الظهور فوق التطبيقات مش ممنوحة على فون ${settings.childName}")
            }
            return CommandOutcome(state = "failed", reason = "no_overlay_permission", ok = false)
        }
        val installed = runCatching { packageManager.getPackageInfo(command.pkg, 0) }.isSuccess
        if (!installed) return CommandOutcome(state = "failed", reason = "app_not_installed", ok = false)

        AppBlockStore(this).put(
            AppBlock(command.pkg, command.until, commandId, System.currentTimeMillis())
        )
        if (!BlockService.start(this)) {
            AppBlockStore(this).remove(command.pkg)
            return CommandOutcome(state = "failed", reason = "service_start_failed", ok = false)
        }
        BlockNotifier.promptAdminIfNeeded(this)
        runCatching {
            TransportHolder.current.sendAlert("block", "اتوقف ${labelOf(command.pkg)} على فون ${settings.childName}")
        }
        return CommandOutcome(state = "active")
    }

    /** Lifting a block wins over anything the end time says, and takes effect before the ack. */
    private suspend fun applyUnblock(command: Command.Unblock, commandId: String): CommandOutcome {
        runCatching { client?.reportState(commandId, "received") }
        if (command.pkg.isBlank()) return CommandOutcome(state = "failed", reason = "bad_package", ok = false)
        val store = AppBlockStore(this)
        store.remove(command.pkg)
        if (store.isEmpty()) BlockService.stop(this)
        runCatching { TransportHolder.current.sendAlert("unblock", "اتفك الحجب عن ${labelOf(command.pkg)}") }
        return CommandOutcome(state = "active")
    }

    private fun labelOf(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
