package com.amaan.app

import android.location.Location
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Sends the documented shapes to the relay. A photo is stored in the relay's database until the
 * parent fetches it (one fetch is enough: the next cleanup sweep deletes it) or until seven days
 * pass, whichever comes first.
 */
class RelayTransport(private val client: RelayClient) : RemoteTransport {

    override suspend fun sendStatus(status: Status) = withContext(Dispatchers.IO) {
        client.postEvent(
            JSONObject()
                .put("type", "status")
                .put("battery", status.batteryPct)
                .put("locked", status.locked)
                // The parent shows this so the two people can compare eleven characters and be sure
                // the phone they are looking at is the phone in their hand.
                .put("fp", client.fingerprint())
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

    override suspend fun sendPhoto(file: File, kind: String): Boolean = withContext(Dispatchers.IO) {
        var code = payload(file, PHOTO_MAX_EDGE_PX, PHOTO_MAX_BYTES)?.let { client.postPhoto(it, kind) } ?: -1
        if (accepted(code)) {
            lastCode = code
            file.delete()
            return@withContext true
        }
        // One more attempt, smaller still, before telling the parent why it did not land.
        val second = payload(file, SMALL_MAX_EDGE_PX, SMALL_MAX_BYTES)
        if (second != null) code = client.postPhoto(second, kind)
        lastCode = code
        if (accepted(code)) {
            file.delete()
            return@withContext true
        }
        // The capture is kept, not deleted: the caller queues it and retries when the channel is back.
        false
    }

    override suspend fun sendApps(apps: List<Pair<String, String>>) = withContext(Dispatchers.IO) {
        client.postApps(apps)
        Unit
    }

    private fun accepted(code: Int): Boolean = code == 200 || code == 201

    /** The photo as it will be uploaded: sent as-is when it already fits, re-encoded when it does not. */
    private fun payload(file: File, maxEdge: Int, maxBytes: Int): ByteArray? {
        if (file.length() in 1..maxBytes.toLong()) return runCatching { file.readBytes() }.getOrNull()
        val prepared = CameraTools.recompress(file, maxEdge = maxEdge, maxBytes = maxBytes) ?: return null
        return try {
            runCatching { prepared.readBytes() }.getOrNull()
        } finally {
            prepared.delete()
        }
    }

    companion object {
        /** The relay's own budget for a photo: 720 px on the long edge and under 280 KB. */
        const val PHOTO_MAX_EDGE_PX = 720
        const val PHOTO_MAX_BYTES = 280 * 1024
        const val SMALL_MAX_EDGE_PX = 640
        const val SMALL_MAX_BYTES = 180 * 1024

        /** The status the last upload ended with, so the phone can say why it failed. */
        @Volatile
        var lastCode: Int = 0
            private set
    }
}
