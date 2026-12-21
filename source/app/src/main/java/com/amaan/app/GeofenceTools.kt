package com.amaan.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingClient
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices

private const val REQUEST_ID = "amaan_safe_zone"

object GeofenceTools {
    private fun pendingIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, GeofenceReceiver::class.java)
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * Registers both directions. Watching ENTER as well as EXIT is what lets the parent see
     * "خرجت" and then "رجعت" instead of a single alert that never repeats.
     */
    @SuppressLint("MissingPermission")
    fun arm(ctx: Context, lat: Double, lng: Double, radiusMeters: Float, onDone: (Boolean) -> Unit) {
        val client: GeofencingClient = LocationServices.getGeofencingClient(ctx)
        val fence = Geofence.Builder()
            .setRequestId(REQUEST_ID)
            .setCircularRegion(lat, lng, radiusMeters)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT or Geofence.GEOFENCE_TRANSITION_ENTER)
            .build()
        val request = GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(fence).build()
        client.removeGeofences(pendingIntent(ctx)).addOnCompleteListener {
            client.addGeofences(request, pendingIntent(ctx))
                .addOnSuccessListener { onDone(true) }
                .addOnFailureListener { onDone(false) }
        }
    }

    fun disarm(ctx: Context, onDone: () -> Unit) {
        LocationServices.getGeofencingClient(ctx).removeGeofences(pendingIntent(ctx))
            .addOnCompleteListener { onDone() }
    }
}
