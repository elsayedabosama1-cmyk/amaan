package com.amaan.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build

/**
 * The difference between "hard to uninstall" and "cannot be uninstalled", said plainly.
 *
 * A plain device administrator can be switched off by whoever holds the phone — Settings → Device
 * admin apps → deactivate — and once it is off, the app is an ordinary app that uninstalls with one
 * tap. Only a **Device Owner** can block uninstall (`setUninstallBlocked`), and a Device Owner cannot
 * be deactivated from Settings at all: removing it needs the owner app itself or a factory reset.
 *
 * Device Owner is not something the app can grant itself. The phone has to be provisioned for it:
 * `adb shell dpm set-device-owner com.amaan.app/.BlockAdminReceiver` on a freshly installed app, or
 * a QR at setup. This file therefore reports which of the three states the phone is really in — so
 * the parent is never told "protected" while the app is only an administrator.
 */
object DeviceOwner {

    enum class Level {
        /** The app owns the device: it can block uninstall and cannot be switched off from Settings. */
        OWNER,

        /** A plain administrator: uninstall protection is a warning, not a wall. */
        ADMIN,

        /** No administrator at all: one tap removes the app. */
        NONE
    }

    fun level(ctx: Context): Level {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return Level.NONE
        val owner = runCatching { dpm.isDeviceOwnerApp(ctx.packageName) }.getOrDefault(false)
        if (owner) return Level.OWNER
        val active = runCatching { dpm.isAdminActive(admin(ctx)) }.getOrDefault(false)
        return if (active) Level.ADMIN else Level.NONE
    }

    /**
     * Asks the system to refuse uninstalling this app. Returns true only when the app really is the
     * owner — a plain administrator cannot do this, and pretending otherwise is the exact lie this
     * file exists to prevent.
     */
    fun blockUninstall(ctx: Context): Boolean {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        if (!runCatching { dpm.isDeviceOwnerApp(ctx.packageName) }.getOrDefault(false)) return false
        return runCatching { dpm.setUninstallBlocked(admin(ctx), ctx.packageName, true) }.isSuccess
    }

    /** What the system says right now, not what was requested earlier. */
    fun uninstallBlocked(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        return runCatching { dpm.isUninstallBlocked(admin(ctx), ctx.packageName) }.getOrDefault(false)
    }

    /** One honest sentence for the parent, in the words that match the state the phone is in. */
    fun statusText(ctx: Context): String = when (level(ctx)) {
        Level.OWNER ->
            if (uninstallBlocked(ctx)) "حماية الحذف مكتملة: التطبيق مالك الجهاز، والحذف ممنوع من النظام."
            else "التطبيق مالك الجهاز، بس النظام لسه ما أكدش منع الحذف."
        Level.ADMIN ->
            "حماية الحذف ناقصة: التطبيق مسؤول جهاز عادي. أي حد يقدر يلغي التفعيل من الإعدادات ويحذف التطبيق. " +
                "عشان الحذف يتمنع فعلًا، الموبايل لازم يتجهّز كـDevice Owner."
        Level.NONE ->
            "حماية الحذف مش مفعّلة خالص: التطبيق مش مسؤول جهاز، والحذف بضغطة واحدة."
    }

    private fun admin(ctx: Context): ComponentName = ComponentName(ctx, BlockAdminReceiver::class.java)
}
