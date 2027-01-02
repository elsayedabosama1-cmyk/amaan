package com.amaan.app

import android.content.Context
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*

/**
 * Live camera stream: frames sent one after another while the stream is on. One stream at a time,
 * it stops itself when its window ends, and it needs the phone's own "stream allowed" switch on.
 * The phone sees the same notification for every frame that a single photo request shows.
 */
object Streamer {
    const val MAX_SECONDS = 60
    const val DEFAULT_SECONDS = 30
    private const val FRAME_INTERVAL_MS = 2_000L

    @Volatile
    var isRunning: Boolean = false
        private set

    private var job: Job? = null

    /** Returns false when a stream is already running or the phone has not allowed streaming. */
    fun start(ctx: Context, owner: LifecycleOwner, front: Boolean, seconds: Int = DEFAULT_SECONDS): Boolean {
        if (isRunning) return false
        if (!Settings(ctx).streamAllowed) return false
        isRunning = true
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val until = System.currentTimeMillis() + seconds.coerceIn(5, MAX_SECONDS) * 1000L
            var frames = 0
            try {
                while (isActive && System.currentTimeMillis() < until) {
                    // The same rule as a single photo, applied to every frame: no visible
                    // notification means no picture, so a stream that cannot announce itself ends.
                    if (Notify.captureBlockedReason(ctx) != null) {
                        runCatching {
                            TransportHolder.current.sendAlert(
                                "capture_blocked",
                                ProtectionCheck.captureBlockedText(Notify.captureBlockedReason(ctx)!!),
                            )
                        }
                        break
                    }
                    val file = CameraTools.capture(ctx, owner, front)
                    if (file != null) {
                        TransportHolder.current.sendPhoto(file, "stream")
                        frames++
                    }
                    delay(FRAME_INTERVAL_MS)
                }
            } catch (_: CancellationException) {
                // stopped by the phone or by a new command
            } finally {
                isRunning = false
                runCatching { TransportHolder.current.sendAlert("stream_end", "خلص بث الكاميرا — $frames صورة.") }
            }
        }
        return true
    }

    fun stop() {
        job?.cancel()
        job = null
        isRunning = false
    }
}
