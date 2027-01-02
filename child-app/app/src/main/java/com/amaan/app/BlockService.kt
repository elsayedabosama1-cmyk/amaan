package com.amaan.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Holds the block monitor and its foreground notification.
 *
 * Separate from GuardService on purpose: GuardService stops itself when the location permission is
 * gone, and a block must not die because of a permission that has nothing to do with it. The type
 * is specialUse, which is what a always-on monitor that is not location, camera, media or data
 * transfer is; Android 14 requires a declared type.
 */
class BlockService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private lateinit var overlay: BlockOverlay

    override fun onCreate() {
        super.onCreate()
        overlay = BlockOverlay(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "أمان - حجب التطبيقات", NotificationManager.IMPORTANCE_LOW)
        )
        startForegroundCompat()
        // Read by the child's own screen: a block monitor that was asked to start and refused looks
        // exactly like one that is running, and only one of them blocks anything.
        Settings(this).blockServiceRunning = true
        monitorJob = scope.launch {
            BlockMonitor(this@BlockService, overlay) { block, state, reason -> onClosed(block, state, reason) }.run()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        Settings(this).blockServiceRunning = false
        monitorJob?.cancel()
        overlay.hide()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * The monitor drops a block itself when it expires or can no longer be honoured; here it is
     * reported so the parent stops believing it is still on, and the service winds down when
     * nothing is left.
     */
    private fun onClosed(block: AppBlock, state: String, reason: String?) {
        BlockReporter.report(this, block.commandId, state, reason)
        if (AppBlockStore(this).isEmpty()) {
            runCatching { stopSelf() }
        }
    }

    private fun startForegroundCompat() {
        val notif = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("أمان — حجب التطبيقات")
            .setContentText("الحجب شغّال")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ID, notif)
            }
        }
    }

    companion object {
        private const val CHANNEL = "amaan_block"
        private const val ID = 12

        /** True when the service was actually asked to start; false means the platform refused. */
        fun start(ctx: Context): Boolean = runCatching {
            val intent = Intent(ctx, BlockService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
            true
        }.getOrDefault(false)

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, BlockService::class.java)) }
        }
    }
}
