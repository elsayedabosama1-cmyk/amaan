package com.amaan.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
import java.io.File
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

    /**
     * The one owner of the camera. It serialises a capture and a stream, and it is the only place
     * that says what the camera is doing right now (the settings screen reads [CameraState]).
     */
    private val camera = CameraOwner(CameraToolsBinding()).also { CameraState.install(it) }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("amaan_guard", "أمان", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("amaan_alert", "أمان - تنبيهات", NotificationManager.IMPORTANCE_HIGH))

        if (ConsentStore(this).isActive && Settings(this).paired) startChannel()
    }

    /** Opens the command socket and the polling fallback. Safe to call twice. */
    private fun startChannel() {
        // Consent is checked at the service boundary too: onCreate can run before onStartCommand,
        // and no socket/polling request may start before the monitored person has accepted disclosure.
        if (!ConsentStore(this).isActive) return
        if (channel != null) return
        val settings = Settings(this)
        if (!settings.paired) return
        val relay = RelayClient(this, settings)
        client = relay
        TransportHolder.current = RelayTransport(relay)
        channel = CommandChannel(
            ctx = this,
            client = relay,
            onCommand = { command -> execute(command) },
            onRevoked = { onRevokedByParent() },
        ).also { it.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Nothing runs on a phone where the person has not accepted the disclosure.
        if (!ConsentStore(this).isActive) {
            stopSelf()
            return START_NOT_STICKY
        }

        val settings = Settings(this)
        val name = settings.childName
        val notif = NotificationCompat.Builder(this, "amaan_guard")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("أمان شغال")
            .setContentText("$name عارفة إن الجهاز ده متابَع من والدها")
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

        // Anything the phone could not send while it was offline (a stop notice, for one) goes out now.
        StopReporter.flush(this)
        PhotoRetry.flush(this)

        // First contact right after pairing: the parent should see this phone immediately, not
        // after the next beacon interval.
        if (settings.paired) {
            GuardWatchdog.schedule(this)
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
            camera.endStream()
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
            if (!settings.paired) continue
            TransportHolder.current.sendStatus(DeviceStatus.read(this))
            LocationTools.current(this)?.let { TransportHolder.current.sendLocation(it) }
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

    /** The one place a command is carried out. */
    suspend fun execute(command: Command) {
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
                    camera.endStream()
                    TransportHolder.current.sendAlert("stream", "البث اتوقف.")
                } else if (!settings.streamAllowed) {
                    TransportHolder.current.sendAlert("stream_blocked", "البث مقفول من إعدادات الفون — مردش.")
                    throw IgnoredCommand("بث الكاميرا مقفول من إعدادات الفون")
                } else if (!camera.beginStream(front = true)) {
                    throw IgnoredCommand(camera.lastError)
                } else if (!Streamer.start(this, this, front = true)) {
                    camera.endStream()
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
                if (!camera.beginCapture(command.front)) {
                    runCatching { TransportHolder.current.sendAlert("photo_blocked", camera.lastError) }
                    throw IgnoredCommand(camera.lastError)
                }
                alert("📸 بيتم التقاط صورة دلوقتي لأن والدك طلبها")
                var captured: File? = null
                val file = try {
                    withCameraType { CameraTools.capture(this, this, command.front) }
                        .also { captured = it }
                } finally {
                    // The slot is freed even when the capture throws; the reason comes from CameraTools.
                    camera.endCapture(captured?.absolutePath)
                }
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
                    return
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
                settings.guardOn = false
                settings.notice = "الحماية اتوقفت بموافقة والدك"
                TransportHolder.current.sendAlert("protection_off", "الحماية اتوقفت بموافقة والدك على فون ${settings.childName}")
                stopSelf()
            }
        }
    }
}
