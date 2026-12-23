package com.amaan.parent.sync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.amaan.parent.data.ParentRepository
import com.amaan.parent.notify.Notifier

/**
 * Keeps the parent socket open while the app is in the background, so a zone alert or a photo
 * still lands as a notification. Without a push service this is the only way to stay live;
 * the relay's polling is the fallback whenever the socket is down.
 */
class ParentSyncService : Service() {

    private var holding = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannels(this)
        // specialUse exists from API 34; older platforms take the two-argument call and read the
        // type from the manifest. Either way the type is the same one declared there.
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                Notifier.ID_SYNC,
                Notifier.syncNotification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(Notifier.ID_SYNC, Notifier.syncNotification(this))
        }

        val repo = ParentRepository.get(this)
        if (!repo.store.registered || repo.store.baseUrl.isBlank()) {
            stopSelf()
            return
        }
        repo.acquire()
        holding = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    /**
     * Android 14 and 15 call this when the system stops a foreground service that ran past a
     * platform limit. Stopping quietly and re-arming the watchdog is what keeps the parent from
     * silently losing alerts; ignoring it ends in RemoteServiceException instead.
     */
    override fun onTimeout(startId: Int) = onForegroundTimeout()

    override fun onTimeout(startId: Int, fgsType: Int) = onForegroundTimeout()

    private fun onForegroundTimeout() {
        ParentWatchdog.schedule(this)
        stopSelf()
    }

    override fun onDestroy() {
        if (holding) ParentRepository.get(this).release()
        holding = false
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context, Intent(context, ParentSyncService::class.java)
                )
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ParentSyncService::class.java)) }
        }
    }
}
