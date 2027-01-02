package com.amaan.app

import android.location.Location
import java.io.File

/**
 * The only seam between the guard service and the relay. Phase 1 shipped [NoopTransport] so the
 * app could run with no network path at all; phase 4 injects [RelayTransport].
 *
 * The shapes here are the contract the parent app reads: battery/locked for status, lat/lon/
 * accuracy for location, a short message for alerts, and a JPEG for a photo.
 */
interface RemoteTransport {
    suspend fun sendStatus(status: Status)
    suspend fun sendLocation(location: Location)
    suspend fun sendAlert(kind: String, message: String)
    /** True only when the relay accepted the photo; false means the caller must keep it. */
    suspend fun sendPhoto(file: File, kind: String): Boolean
    /** The apps this phone can be blocked from, as package to label. */
    suspend fun sendApps(apps: List<Pair<String, String>>)
}

/** Does nothing: used only when the device is not paired yet. */
object NoopTransport : RemoteTransport {
    override suspend fun sendStatus(status: Status) = Unit
    override suspend fun sendLocation(location: Location) = Unit
    override suspend fun sendAlert(kind: String, message: String) = Unit
    override suspend fun sendPhoto(file: File, kind: String) = false
    override suspend fun sendApps(apps: List<Pair<String, String>>) = Unit
}

/** Single injection point, so no class reaches for a global transport of its own. */
object TransportHolder {
    @Volatile
    var current: RemoteTransport = NoopTransport
}
