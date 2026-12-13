package io.webfon.sdk

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.random.Random

internal val http by lazy { OkHttpClient() }

/**
 * The native socket (Engage only): one WebSocket with the widget's liveness and reconnect rules (useSocket.js): pong to the
 * server's ping, closed after 60 s of silence, reconnected after 3–30 s, jittered.
 */
internal class Socket {
    /**
     * The upgrade URL with a fresh token and proof, for every attempt; `fresh`: the last attempt got no frame (its token was
     * likely refused), so mint a new one. null: nothing could be minted, the backoff tries again.
     */
    var url: suspend (fresh: Boolean) -> String? = { null }
    var onFrame: (JSONObject) -> Unit = {}
    var onPing: () -> Unit = {}

    /** A frame came on this connection (`auth:success` is always first): it is open and authenticated. */
    var connected = false
        private set

    private var loop: Job? = null
    private var socket: WebSocket? = null

    fun open() {
        if (loop == null) loop = scope.launch { run() }
    }

    fun close() {
        loop?.cancel()
        loop = null
        socket?.close(1001, null)
        socket = null
        connected = false
    }

    /** The identity changed: a new connection at once, with the new identity's token. */
    fun reconnect() {
        if (loop == null) return
        close()
        open()
    }

    fun send(frame: JSONObject) {
        if (connected) socket?.send(frame.toString())
    }

    private suspend fun run() {
        var pause = FIRST_DELAY
        var fresh = false
        while (true) {
            url(fresh)?.let {
                val opened = receive(it)
                connected = false
                if (opened) pause = FIRST_DELAY
                fresh = !opened
            }
            val (wait, next) = backoff(pause)
            pause = next
            delay(wait)
        }
    }

    /** Reads frames until the connection ends; whether any came. */
    private suspend fun receive(url: String): Boolean {
        val frames = Channel<String>(Channel.UNLIMITED)
        val connection = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { frames.trySend(text) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { frames.close() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { frames.close() }
        })
        socket = connection
        var opened = false
        try {
            while (true) {
                // Behind Cloudflare a dead tunnel never reports a close: silence past the server's liveness timeout ends it.
                val text = withTimeoutOrNull(STALE) { frames.receiveCatching().getOrNull() } ?: return opened
                opened = true
                connected = true
                val frame = try { JSONObject(text) } catch (e: JSONException) { continue }
                if (frame.text("type") == "ping") {
                    connection.send("""{"action":"pong"}""")
                    onPing()
                } else onFrame(frame)
            }
        } finally {
            connection.close(1001, null)
        }
    }

    companion object {
        const val FIRST_DELAY = 3_000L
        const val MAX_DELAY = 30_000L
        const val STALE = 60_000L

        /** The upgrade URL: the config's `socket_uri` (a host and path) over wss, `app=android` for the socket's app columns. */
        fun url(socketUri: String, token: String, proof: String): String {
            val host = socketUri.replace(Regex("^(https?|wss?)://", RegexOption.IGNORE_CASE), "")
            return "wss://$host?token=${URLEncoder.encode(token, "UTF-8")}&dpop=${URLEncoder.encode(proof, "UTF-8")}&app=android"
        }

        /**
         * The wait before the next attempt (50–100 % of the delay: a socket deploy drops every app at once) and the delay after
         * it (doubled, 30 s at most).
         */
        fun backoff(delay: Long) = Random.nextLong(delay / 2, delay + 1) to minOf(delay * 2, MAX_DELAY)
    }
}

/** A field's text; null when it is missing or JSON's null, which `optString` would call "null". */
internal fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name)
