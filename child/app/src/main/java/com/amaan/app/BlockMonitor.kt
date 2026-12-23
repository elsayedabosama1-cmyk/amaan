package com.amaan.app

import android.app.usage.UsageEvents
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * The loop behind a block: once a second it asks the platform which package is in front and, when
 * that package is blocked, covers the screen.
 *
 * It is also the place that notices a block can no longer be honoured — the app was uninstalled, or
 * the usage/overlay access was taken away — and says so through [onClosed] instead of leaving the
 * parent believing a block is on when it is not.
 *
 * Two signals for the foreground package, because queryEvents alone is not reliable on every OEM
 * build (there are reports of it lagging on Android 14+): the newest ACTIVITY_RESUMED event, and the
 * aggregated stat with the newest lastTimeUsed when that one is fresher and still recent.
 */
class BlockMonitor(
    private val ctx: Context,
    private val overlay: BlockOverlay,
    private val onClosed: (block: AppBlock, state: String, reason: String?) -> Unit,
) {

    @Volatile
    var lastForeground: String? = null
        private set

    /** How old the newest usage event is, in ms. -1 when nothing came back at all. */
    @Volatile
    var lastEventAgeMs: Long = -1L
        private set

    suspend fun run() {
        val store = AppBlockStore(ctx)
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            val (active, expired) = store.split(now)
            expired.forEach { onClosed(it, "expired", null) }

            // A block that can no longer be honoured is closed here with the reason, once.
            if (active.isNotEmpty()) {
                val lost = when {
                    !AppBlockPermissions.usageAccess(ctx) -> "no_usage_access"
                    !AppBlockPermissions.canDrawOverlays(ctx) -> "no_overlay_permission"
                    else -> null
                }
                if (lost != null) {
                    active.forEach {
                        store.remove(it.pkg)
                        onClosed(it, "failed", lost)
                    }
                    overlay.hide()
                    delay(POLL_MS)
                    continue
                }

                val gone = active.filterNot { installed(it.pkg) }
                if (gone.isNotEmpty()) {
                    gone.forEach {
                        store.remove(it.pkg)
                        onClosed(it, "failed", "app_uninstalled")
                    }
                }
            }

            val stillActive = store.split(now).first
            val foreground = foreground(now)
            if (foreground != null) lastForeground = foreground
            val hit = stillActive.firstOrNull { it.pkg == foreground }
            if (hit != null && foreground != ctx.packageName) {
                overlay.show(hit.pkg, labelOf(hit.pkg), hit.until, now)
            } else {
                overlay.hide()
            }
            delay(POLL_MS)
        }
    }

    private fun installed(pkg: String): Boolean =
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private fun foreground(now: Long): String? {
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        var pkg: String? = null
        var best = 0L

        runCatching {
            val events = usm.queryEvents(now - 60_000L, now)
            val event = UsageEvents.Event()
            while (events != null && events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && event.timeStamp >= best) {
                    best = event.timeStamp
                    pkg = event.packageName
                }
            }
        }
        lastEventAgeMs = if (best > 0L) now - best else -1L

        runCatching {
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 300_000L, now)
            var statPkg: String? = null
            var statBest = 0L
            stats?.forEach { s: UsageStats ->
                if (s.lastTimeUsed > statBest) {
                    statBest = s.lastTimeUsed
                    statPkg = s.packageName
                }
            }
            if (statBest > best && now - statBest < 5_000L) {
                pkg = statPkg
                lastEventAgeMs = now - statBest
            }
        }
        return pkg
    }

    private fun labelOf(pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private companion object {
        const val POLL_MS = 1_000L
    }
}
