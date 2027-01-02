package com.amaan.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Fires when the monitored phone crosses the safe zone in either direction. Only ever reports -
 * never deletes or moves anything - and the zone stays armed so the next crossing also reports.
 *
 * A crossing is only reported while protection is actually on: consent accepted on this phone, the
 * guard switched on, and the phone paired. The old check was pairing alone, so a phone whose owner
 * had withdrawn consent, or switched protection off, still sent "خرجت من المنطقة الآمنة" and her
 * location with it — a report the consent text does not cover, and one the parent would read as a
 * working protection that is not working.
 *
 * When the gate refuses, the registration is removed too: a geofence outlives the service that armed
 * it, so leaving it in place would keep the next crossing queued up for whenever protection came
 * back.
 */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        val exit = event.geofenceTransition == Geofence.GEOFENCE_TRANSITION_EXIT
        val enter = event.geofenceTransition == Geofence.GEOFENCE_TRANSITION_ENTER
        if (!exit && !enter) return

        val settings = Settings(ctx)
        if (!ProtectionCheck.zoneAlertsAllowed(ConsentStore(ctx).isActive, settings.guardOn, settings.paired)) {
            settings.geofenceArmed = false
            runCatching { GeofenceTools.disarm(ctx) {} }
            return
        }
        val name = settings.childName
        val kind = if (exit) "zone_exit" else "zone_enter"
        val message = if (exit) "$name خرجت من المنطقة الآمنة" else "$name رجعت للمنطقة الآمنة"
        val loc = event.triggeringLocation

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TransportHolder.current.sendAlert(kind, message)
                if (loc != null) TransportHolder.current.sendLocation(loc)
            } finally {
                pending.finish()
            }
        }
    }
}
