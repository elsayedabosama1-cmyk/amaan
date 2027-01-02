package com.amaan.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager

/**
 * The apps a block may never touch, checked on this phone before anything is stored.
 *
 * The relay refuses the same names, but the phone knows two things the relay cannot: which launcher
 * and which dialer this device actually uses. A block that would take away the phone, the emergency
 * path or Amaan itself is refused with a reason instead of being applied.
 */
object ProtectedApps {

    private val STATIC = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.emergency",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.launcher",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        // Amaan itself, child and parent.
        "com.amaan.app",
        "com.amaan.parent",
    )

    private val PREFIXES = listOf("com.android.internal.", "com.android.providers.")

    fun isProtected(ctx: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return true
        if (pkg == ctx.packageName) return true
        if (STATIC.contains(pkg)) return true
        if (PREFIXES.any { pkg.startsWith(it) }) return true
        if (pkg == defaultDialer(ctx)) return true
        if (pkg == defaultHome(ctx)) return true
        return false
    }

    /** The dialer this phone actually uses, which is what the emergency call path goes through. */
    fun defaultDialer(ctx: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 23) {
            (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).defaultDialerPackage
        } else {
            null
        }
    }.getOrNull()

    /** The active launcher, which must stay usable whatever the parent asks for. */
    fun defaultHome(ctx: Context): String? = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ctx.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()
}
