package com.amaan.parent.net

import android.os.Handler
import android.os.Looper
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

/**
 * GET /v1/ws/parent, signed like every other call.
 *
 * The relay pushes:
 *   {"type":"event","event":{id,type,created_at}}      -> refresh the events list
 *   {"type":"photo",id,kind,bytes,sha256,created_at}   -> a metadata text frame,
 *   <binary frame>                                      then the JPEG as a binary frame
 *   {"type":"revoked"}                                  -> this device was revoked
 *   {"type":"pong"}
 */
class AmaanSocket(
    private val api: AmaanApi,
    private val isConfigured: () -> Boolean,
    private val onEventPushed: () -> Unit,
    private val onPhotoPushed: (JSONObject, ByteArray) -> Unit,
    private val onRevoked: () -> Unit,
    private val onConnection: (Boolean) -> Unit
) {

    private val main = Handler(Looper.getMainLooper())
    private var socket: WebSocket? = null
    private var running = false
    private var attempt = 0
    private var pendingPhoto: JSONObject? = null

    private val pingTask = object : Runnable {
        override fun run() {
            if (!running) return
            runCatching { socket?.send("""{"type":"ping"}""") }
            main.postDelayed(this, 25_000L)
        }
    }

    fun start() {
        if (running) return
        running = true
        attempt = 0
        connect()
    }

    fun stop() {
        running = false
        main.removeCallbacks(pingTask)
        runCatching { socket?.close(1000, "bye") }
        socket = null
        pendingPhoto = null
        onConnection(false)
    }

    private fun connect() {
        if (!running) return
        if (!isConfigured()) {
            onConnection(false)
            return
        }
        val request = try {
            api.signedRequest("GET", "/v1/ws/parent", null, urlOverride = api.wsUrl("/v1/ws/parent"))
        } catch (e: Exception) {
            scheduleReconnect()
            return
        }
        socket = api.socketClient.newWebSocket(request, listener)
        main.removeCallbacks(pingTask)
        main.postDelayed(pingTask, 25_000L)
    }

    private fun scheduleReconnect() {
        if (!running) return
        attempt += 1
        val delayMs = (1000L shl (attempt.coerceAtMost(5) - 1)).coerceAtMost(30_000L)
        main.postDelayed({ if (running) connect() }, delayMs)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            attempt = 0
            pendingPhoto = null
            onConnection(true)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (obj.optString("type")) {
                "event" -> onEventPushed()
                "photo" -> pendingPhoto = obj
                "revoked" -> {
                    onRevoked()
                    stop()
                }
                "pong" -> Unit
                else -> Unit
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val meta = pendingPhoto ?: return
            pendingPhoto = null
            onPhotoPushed(meta, bytes.toByteArray())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            onConnection(false)
            socket = null
            scheduleReconnect()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            onConnection(false)
            socket = null
            if (running) scheduleReconnect()
        }
    }
}
