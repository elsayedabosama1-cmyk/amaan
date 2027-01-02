package com.amaan.app

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Publishes the list of apps this phone can be blocked from, so the parent picks from what is
 * really installed instead of typing package names.
 *
 * The list is uploaded when it changes and at most once every twelve hours otherwise; the relay
 * replaces the whole list on every upload, so an app that was uninstalled disappears on its own.
 */
object AppListReporter {

    private const val UPLOAD_EVERY_MS = 12 * 60 * 60 * 1000L

    suspend fun uploadIfNeeded(ctx: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        val settings = Settings(ctx)
        // Optional, and off by default: an installed-app list says a lot about a person. Blocking
        // still works from the parent's own list, so nothing breaks when this is off.
        if (!settings.appListSharing) return@withContext
        if (!settings.paired || settings.relayUrl.isBlank() || settings.deviceId.isBlank()) return@withContext
        val apps = launcherApps(ctx)
        if (apps.isEmpty()) return@withContext

        val signature = apps.joinToString("|") { it.first + ":" + it.second }
        val hash = Integer.toHexString(signature.hashCode())
        val now = System.currentTimeMillis()
        val stale = now - settings.lastAppsAt > UPLOAD_EVERY_MS
        if (!force && hash == settings.lastAppsHash && !stale) return@withContext

        if (RelayClient(ctx, settings).postApps(apps)) {
            settings.lastAppsHash = hash
            settings.lastAppsAt = now
        }
    }

    /** Every app with a launcher icon, minus this one. Sorted by label, deduplicated by package. */
    fun launcherApps(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        val seen = LinkedHashMap<String, String>()
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val label = info.loadLabel(pm)?.toString()?.take(100)?.ifBlank { pkg } ?: pkg
            seen[pkg] = label
        }
        return seen.map { it.key to it.value }.sortedBy { it.second.lowercase() }
    }
}
