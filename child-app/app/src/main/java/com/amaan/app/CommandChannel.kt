package com.amaan.app

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Receives commands.
 *
 * The relay is the source of truth: a command stays queued until this phone acks it, and the relay
 * hands back the oldest queued one. So the poll is the delivery guarantee and the socket is only
 * there to make it fast. An earlier version trusted the socket completely (it polled only when the
 * socket *looked* closed), and a socket that died silently in the network left the phone deaf while
 * it still believed it was connected. That is the bug this class no longer has:
 *
 *  - the poll runs on a fixed cadence whatever the socket says;
 *  - the socket sends an app-level ping and expects a pong, and OkHttp also pings at the protocol
 *    level, so a dead connection is noticed and replaced instead of being kept forever;
 *  - a command id is carried out once and only once, even if the relay re-serves it;
 *  - every command is acked, so a failure can never block the queue behind it;
 *  - every command leaves a line in [CommandLog].
 */
class CommandChannel(
    private val ctx: Context,
    private val client: RelayClient,
    private val onCommand: suspend (Command, String) -> CommandOutcome,
    private val onRevoked: () -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Ids already reported as repeats, so a relay that keeps re-serving one does not flood the log. */
    private val repeatLogged: MutableSet<String> = Collections.synchronizedSet(HashSet())

    @Volatile private var socketAlive = false
    @Volatile private var lastPong = 0L
    private var socket: WebSocket? = null
    private var wsClient: OkHttpClient? = null

    fun start() {
        scope.launch { socketLoop() }
        scope.launch { pollLoop() }
    }

    fun stop() {
        runCatching { socket?.close(1000, "bye") }
        scope.cancel()
    }

    /* ------------------------------------------------------------------ socket */

    /** A separate client for the socket: no read timeout, and a protocol ping so a dead peer is caught. */
    private fun wsClient(): OkHttpClient = wsClient ?: client.http().newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
        .also { wsClient = it }

    private suspend fun socketLoop() {
        var backoff = 3_000L
        while (currentCoroutineContext().isActive) {
            val request = client.socketRequest("/v1/ws/child")
            if (request == null) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000L)
                continue
            }
            var opened = false
            val closed = CompletableDeferred<Unit>()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened = true
                    lastPong = System.currentTimeMillis()
                    socketAlive = true
                    // A fresh connection may have missed a push; the poll picks it up within seconds.
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    lastPong = System.currentTimeMillis()
                    handle(text, "سوكيت")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    socketAlive = false
                    runCatching { webSocket.close(1000, null) }
                    closed.complete(Unit)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    socketAlive = false
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    socketAlive = false
                    closed.complete(Unit)
                }
            }
            val ws = wsClient().newWebSocket(request, listener)
            socket = ws
            val keepAlive = scope.launch { keepAlive(ws) }
            closed.await()
            keepAlive.cancel()
            socketAlive = false
            socket = null
            // A connection that worked gets retried quickly; a relay that stays unreachable backs off.
            backoff = if (opened) 3_000L else (backoff * 2).coerceAtMost(30_000L)
            delay(backoff)
        }
    }

    /**
     * App-level liveness. OkHttp's protocol ping already fails the connection when the peer stops
     * answering; this adds a second check with a plain JSON ping the relay answers with a pong.
     */
    private suspend fun keepAlive(ws: WebSocket) {
        while (currentCoroutineContext().isActive) {
            delay(25_000L)
            if (!socketAlive) return
            runCatching { ws.send("""{"type":"ping"}""") }
            if (System.currentTimeMillis() - lastPong > 75_000L) {
                // Nothing came back for three pings: treat the socket as dead and reconnect.
                runCatching { ws.cancel() }
                socketAlive = false
                return
            }
        }
    }

    /* -------------------------------------------------------------------- poll */

    /**
     * The delivery guarantee. Runs every [POLL_MS] whether or not the socket looks alive, because
     * "looks alive" is exactly what a half-dead connection looks like from inside the app.
     */
    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            val started = System.currentTimeMillis()
            val command = runCatching { client.nextCommand() }.getOrNull()
            if (command != null) dispatch(command, "بول")
            val spent = System.currentTimeMillis() - started
            delay((POLL_MS - spent).coerceAtLeast(2_000L))
        }
    }

    /* ---------------------------------------------------------------- dispatch */

    private fun handle(text: String, source: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (json.optString("type")) {
            "revoked" -> {
                onRevoked()
                return
            }
            "command" -> Unit
            else -> return // pong and event frames need nothing here
        }
        val command = json.optJSONObject("command") ?: return
        dispatch(command, source)
    }

    private fun dispatch(command: JSONObject, source: String) {
        val id = command.optString("id")
        if (id.isBlank()) return
        val type = command.optString("type", "?")
        val settings = Settings(ctx)

        // Nothing runs before this check. The relay sees every command before this phone does, so
        // "it came through the relay" proves nothing about who wrote it: only the parent's signature
        // does. A command with no signature, a stale one, one signed for another relay or another
        // child, or one whose payload was changed on the way, is refused and reported.
        val exp = command.optLong("exp", 0L)
        val verdict = CommandAuth.check(
            parentJwk = settings.parentPubkey.takeIf { it.isNotBlank() },
            expectedAudience = CommandAuth.audienceOf(settings.relayUrl),
            expectedDeviceId = settings.deviceId,
            incoming = CommandAuth.Incoming(
                clientId = command.optString("client_id").ifBlank { null },
                type = type,
                deviceId = command.optString("device_id").ifBlank { null },
                exp = exp,
                signature = command.optString("sig").ifBlank { null },
                payload = command.optJSONObject("payload"),
                audience = command.optString("aud").ifBlank { null },
            ),
            now = System.currentTimeMillis(),
        )
        if (!verdict.ok) {
            refuse(id, type, source, verdict.reason ?: "unknown")
            return
        }

        if (settings.alreadyDone(id)) {
            // Re-served by the relay: ack it again so it leaves the queue, but do not run it twice.
            runCatching { client.ack(id, executed = true) }
            if (repeatLogged.add(id)) {
                CommandLog.add(
                    ctx,
                    CommandLogEntry(System.currentTimeMillis(), id, type, source, "اتجاهل", "أمر متكرر — اتنفذ قبل كده")
                )
            }
            return
        }
        if (!inFlight.add(id)) return // already running right now, no second copy and no log spam

        scope.launch {
            var outcome = "اتنفذ"
            var reason = ""
            var result = CommandOutcome()
            try {
                result = onCommand(map(command), id)
            } catch (e: IgnoredCommand) {
                outcome = "اتجاهل"
                reason = e.message ?: "اتجاهل"
            } catch (e: Exception) {
                outcome = "فشل"
                reason = e.message ?: e::class.java.simpleName
            } finally {
                // Ack in every case: the relay only drops a command when it hears back, and an
                // un-acked one blocks every command queued behind it.
                runCatching {
                    client.ack(
                        id,
                        executed = outcome != "فشل" && result.ok,
                        state = result.state,
                        reason = result.reason ?: reason.ifBlank { null },
                    )
                }
                settings.markDone(id, exp)
                inFlight.remove(id)
                CommandLog.add(ctx, CommandLogEntry(System.currentTimeMillis(), id, type, source, outcome, reason))
            }
        }
    }

    /**
     * A command that is not the parent's. It is acked so it leaves the relay's queue (an un-acked
     * command blocks every command behind it), logged with the reason, and reported to the parent at
     * most once an hour — the person who needs to know is the parent whose command was replaced, not
     * whoever is writing to the relay.
     */
    private fun refuse(id: String, type: String, source: String, reason: String) {
        val settings = Settings(ctx)
        val words = CommandAuth.text(reason)
        runCatching { client.ack(id, executed = false, reason = reason) }
        CommandLog.add(
            ctx,
            CommandLogEntry(System.currentTimeMillis(), id, type, source, "اترفض", words),
        )
        val now = System.currentTimeMillis()
        if (now - settings.lastRefusedAlertAt < REFUSED_ALERT_GAP_MS) return
        settings.lastRefusedAlertAt = now
        scope.launch {
            runCatching { TransportHolder.current.sendAlert("command_refused", words) }
        }
    }

    private fun map(command: JSONObject): Command {
        val payload = command.optJSONObject("payload")
        return when (command.optString("type")) {
            "status" -> Command.Status
            "location" -> Command.Location
            "photo_front" -> Command.Photo(front = true)
            "photo_back" -> Command.Photo(front = false)
            "set_zone" -> Command.SetZone(
                lat = payload?.optDouble("lat", 0.0) ?: 0.0,
                lon = payload?.optDouble("lon", 0.0) ?: 0.0,
                radiusMeters = (payload?.optInt("radius_m", 500) ?: 500).toFloat(),
            )
            "clear_zone" -> Command.ClearZone
            "block" -> Command.Block(
                pkg = payload?.optString("package", "") ?: "",
                until = payload?.optLong("until", 0L) ?: 0L,
            )
            "unblock" -> Command.Unblock(pkg = payload?.optString("package", "") ?: "")
            "stream_start" -> Command.Stream(on = true)
            "stream_stop" -> Command.Stream(on = false)
            "stop_guard" -> Command.StopGuard
            else -> Command.Help
        }
    }

    companion object {
        /** Fixed poll cadence. Ten seconds is fast enough to feel instant and cheap enough for D1. */
        private const val POLL_MS = 12_000L

        /** At most one "your command was refused" alert an hour. */
        private const val REFUSED_ALERT_GAP_MS = 60 * 60 * 1000L
    }
}

/** A handler that deliberately did not carry the command out, with the reason the phone will show. */
class IgnoredCommand(reason: String) : Exception(reason)
