package com.amaan.app

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * A plain device administrator (not a device owner). Its only job is uninstall protection: the
 * system refuses to remove an app while it is an active admin, so deleting this app takes a
 * deliberate trip to Settings first.
 *
 * Activation needs one tap on this phone (Settings > Device admin apps), which is why it is
 * prompted for and never assumed.
 */
class BlockAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        Toast.makeText(context, "حماية الحذف اتفعّلت", Toast.LENGTH_LONG).show()
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Toast.makeText(context, "حماية الحذف اتلغت", Toast.LENGTH_LONG).show()
        // Reported at once instead of waiting for the parent to notice a silence: the app is now one
        // tap from being uninstalled, and that is the moment the parent needs to know.
        StopReporter.report(
            context,
            "حماية الحذف اتلغّت على فون ${Settings(context).childName}: التطبيق بقى قابل للحذف بضغطة.",
        )
        runCatching {
            CoroutineScope(Dispatchers.IO).launch {
                TransportHolder.current.sendAlert(
                    "uninstall_protection_off",
                    "حماية الحذف اتلغّت على فون ${Settings(context).childName}.",
                )
            }
        }
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "لو ألغيت التفعيل، التطبيق هيبقى قابل للحذف بضغطة."
}
