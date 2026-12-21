package com.amaan.app

import android.location.Location
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Sends the documented shapes to the relay. A photo is only ever sent live: if the parent is not
 * connected, the relay drops it, and nothing is stored anywhere.
 */
class RelayTransport(private val client: RelayClient) : RemoteTransport {

    override suspend fun sendStatus(status: Status) = withContext(Dispatchers.IO) {
        client.postEvent(
            JSONObject()
                .put("type", "status")
                .put("battery", status.batteryPct)
                .put("locked", status.locked)
                .put("ts", System.currentTimeMillis())
        )
        Unit
    }

    override suspend fun sendLocation(location: Location) = withContext(Dispatchers.IO) {
        client.postEvent(
            JSONObject()
                .put("type", "location")
                .put("lat", location.latitude)
                .put("lon", location.longitude)
                .put("accuracy", location.accuracy.toDouble())
                .put("ts", System.currentTimeMillis())
        )
        Unit
    }

    override suspend fun sendAlert(kind: String, message: String) = withContext(Dispatchers.IO) {
        client.postEvent(
            JSONObject()
                .put("type", "alert")
                .put("kind", kind)
                .put("ts", System.currentTimeMillis())
                .put("message", message.take(200))
        )
        Unit
    }

    override suspend fun sendPhoto(file: File, kind: String) = withContext(Dispatchers.IO) {
        try {
            var bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext
            if (bytes.size > CameraTools.MAX_BYTES) return@withContext
            if (client.postPhoto(bytes, kind)) return@withContext
            // The relay may still cap photos below our ceiling. Fit its budget and try once more
            // rather than losing the photo the parent asked for.
            val smaller = CameraTools.recompress(file, maxEdge = 720, maxBytes = 280 * 1024)
            if (smaller != null) {
                bytes = runCatching { smaller.readBytes() }.getOrDefault(ByteArray(0))
                if (bytes.isNotEmpty()) client.postPhoto(bytes, kind)
                smaller.delete()
            }
        } finally {
            file.delete()
        }
    }
}
