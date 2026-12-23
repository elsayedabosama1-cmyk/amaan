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
 */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        val exit = event.geofenceTransition == Geofence.GEOFENCE_TRANSITION_EXIT
        val enter = event.geofenceTransition == Geofence.GEOFENCE_TRANSITION_ENTER
        if (!exit && !enter) return

        val settings = Settings(ctx)
        if (!settings.paired) return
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
