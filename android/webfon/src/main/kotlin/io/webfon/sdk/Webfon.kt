package io.webfon.sdk

import android.content.Context
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.max

/** The SDK's own: all of it runs on the main thread, what waits aside. */
internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/**
 * Webfon's widget in an Android app. While the provider's Engage is on and the app is in the foreground, a native socket lists the
 * visitor, reports the screen and shows a ring card when an agent calls; the widget runs in a web view (assets.<domain>/app)
 * opened on demand, under this device's identity.
 */
object Webfon {
    /**
     * Webfon's domain: the widget's page at assets.<domain>, the API at api.<domain>. "webfon.dev" is Webfon's test environment.
     * Set before `start`.
     */
    var domain = "webfon.io"

    /**
     * Starts the SDK for a provider: its widget's ID in the panel. `getToken` is the app's custom login: its backend's socket token
     * for the signed-in user, signed with the provider's secret key, `cnf.jkt` the given jkt; null for a visitor. Throw when the
     * backend cannot answer: the token held stays. It is called on the main thread. Call `start` again when the app's user signs in
     * or out: `getToken` runs again.
     */
    fun start(providerId: String, getToken: (suspend (jkt: String) -> String?)? = null) {
        scope.launch {
            val id = providerId.lowercase()
            val valid = try { UUID.fromString(id).toString() == id } catch (e: IllegalArgumentException) { false }
            if (!valid) {
                Log.e("Webfon", "providerId must be the provider's UUID")
                return@launch
            }
            if (id != pid) {
                disconnect()
                closeWidget()
                pid = id
                stored = Vault.read("member-$id")
                hostToken = null
                socketCache = null
                known = false
            }
            this@Webfon.getToken = getToken
            val asked = ++turn
            val before = stored ?: hostToken
            try {
                val token = getToken?.invoke(withContext(Dispatchers.IO) { Identity.jkt })
                if (asked == turn) {
                    setHost(token)
                    known = true
                }
            } catch (e: Exception) {
                Log.w("Webfon", "getToken failed: the member stays as they were", e)   // the app's backend or the network, no sign-out
            }
            if ((stored ?: hostToken) != before) reconnect()
            resume()
        }
    }

    /**
     * The screen the visitor is on, for the agents' Engage list: its title and, when it has one, its https address. An activity's
     * `onResume` may call it: the same screen again (Android resumes one after every dialog of the system's) is no new one.
     */
    fun setScreen(title: String, url: String? = null) {
        scope.launch {
            if (title == screen.title && (url ?: "") == screen.url) return@launch
            screen = Screen(title, url ?: "")
            pageLoad = true
            visit()
        }
    }

    /** Opens the widget. Opened this way it stays open until its close button. */
    fun open() {
        scope.launch {
            if (pid.isEmpty()) return@launch
            if (widget != null) callOpened = null
            present(null)
        }
    }

    /** Signs the member out: the widget's sign-in and the custom login's token are dropped, the visitor stays. */
    fun logout() {
        scope.launch {
            turn++
            setStored(null)
            setHost(null)
            reconnect()
            (widget ?: returning)?.post(JSONObject().put("type", "logout"))
        }
    }

    /**
     * The widget's events (open, close, login, logout, conversation_started, call_answered, call_ended, message, as on the web),
     * while it is open or behind its launcher. One handler: a second call replaces it. The app's screens stay live under the widget
     * and are not told of it: a video there is paused on `open` and resumed on `close`.
     */
    fun onEvent(handler: (name: String, payload: JSONObject?) -> Unit) {
        scope.launch { this@Webfon.handler = handler }
    }

    // State

    private class Screen(val title: String, val url: String) {
        val shownAt = System.currentTimeMillis()
    }

    internal var pid = ""
        private set
    private var getToken: (suspend (String) -> String?)? = null
    private var handler: ((String, JSONObject?) -> Unit)? = null

    /** A sign-in made in the widget (a code login's setToken, a social login's exchange), kept in the Vault. */
    private var stored: String? = null

    /** `getToken`'s token, in memory: asked again at every start and when due for renewal. */
    private var hostToken: String? = null
    private var renewAt: Long? = null

    /** Counts each `start` and `logout`: what a `getToken` asked before the last one answers is the user's before. */
    private var turn = 0

    /** `getToken` answered since the app's start: before, its signed-in user would read as a visitor. */
    private var known = false
    private var socketUri = ""

    /** A minted socket token and the member token it was minted for. */
    private var socketCache: Pair<String, String?>? = null
    private var screen = Screen("", "")
    private var pageLoad = true
    private var widget: Widget? = null

    /** The same, closed by the visitor in a live call or chat: its page runs on behind the launcher until both are over. */
    internal var minimized: Widget? = null
        private set

    /** The next widget's web view, its page loaded and waiting (prepare). */
    private var prepared: Widget? = null

    /** The widget of a chat that was live when the app was closed, until the server says the chat goes on (bringBack). */
    internal var returning: Widget? = null
        private set
    private var ringCard: RingCard? = null

    /** The call the widget was opened for: it closes with that call. */
    private var callOpened: String? = null

    private val socket = Socket().apply {
        url = { fresh ->
            socketToken(fresh)?.let { token ->
                val proof = withContext(Dispatchers.IO) { try { Identity.proof(token) } catch (e: Exception) { null } }
                proof?.let { Socket.url(socketUri, token, it) }
            }
        }
        onPing = { scope.launch { memberToken() } }   // renews the custom login's token when due
        onFrame = ::frame
    }

    /** The app came to the front (Screens). */
    internal fun entered() {
        // The screen counts as shown again, from now: the time away is no reading.
        pageLoad = true
        screen = Screen(screen.title, screen.url)
        stateChanged()   // a call may still ring in the minimized widget
        scope.launch { resume() }
    }

    /** The app went to the background. */
    internal fun left() {
        disconnect()
        dropReturning()
        stopRinging()   // a minimized widget's too, until the app is back
    }

    /** The config, then the socket while Engage is on and the app is in front (entered runs it again). */
    // shortcut: a failed config read is retried at the next foreground or start(), not on a timer; add one if field data shows it.
    private suspend fun resume() {
        if (pid.isEmpty() || !Screens.inFront) return
        val config = api("/v1/public/provider/$pid").second
        if (config == null || !Screens.inFront) return
        socketUri = config.text("socket_uri") ?: ""
        if (config.optJSONObject("features")?.optBoolean("engage") == true && socketUri.isNotEmpty()) socket.open() else disconnect()
        bringBack()
    }

    /** No socket: no ring and no page kept ready either. A minimized widget's ring is its page's, not this socket's. */
    private fun disconnect() {
        socket.close()
        if (minimized == null) stopRinging()
        discardPrepared()
    }

    /** Another identity: a call ringing the old one is not its to answer (one still ringing the new one rings again). */
    private fun reconnect() {
        stopRinging()
        socket.reconnect()
    }

    // Tokens

    /**
     * The member token in force: a sign-in made in the widget before the app's own (as the web reads its cache before getToken), the
     * app's renewed first when due (authStore.js renewIfDue: 5 min before exp, or half its life).
     */
    internal suspend fun memberToken(): String? {
        if (stored?.let(Identity::usable) == false) setStored(null)
        val at = renewAt
        val getToken = getToken
        if (stored == null && at != null && System.currentTimeMillis() >= at && getToken != null) {
            renewAt = null
            val asked = turn
            try {
                val token = getToken(Identity.jkt)
                if (asked == turn) {
                    setHost(token)
                    if (token == null) reconnect()   // signed out there: back to a visitor; a renewed token keeps the socket
                }
            } catch (e: Exception) {
                // As authStore.js renew(): a throw is no sign-out, the token stays and the next ping asks again.
                if (asked == turn && renewAt == null) renewAt = at
            }
        }
        return stored ?: hostToken
    }

    /** The widget's setToken: a sign-in made in it, or null (its sign-out, an account removal, a refused token). */
    internal fun adopt(token: String?) {
        if (token == (stored ?: hostToken)) return   // our own token echoed back, or nothing to drop
        setStored(token)
        if (token == null) setHost(null)
        reconnect()
    }

    /** A social login's return code and its verifier → the identity token, kept as the widget's sign-in. */
    internal suspend fun exchange(code: String, verifier: String): Boolean {
        val answer = api("/v1/public/provider/$pid/oauth/exchange", body = JSONObject().put("code", code).put("verifier", verifier)).second
        setStored(answer?.text("identity_token") ?: return false)
        reconnect()
        return true
    }

    private fun setStored(token: String?) {
        stored = token
        Vault.write("member-$pid", token)
    }

    private fun setHost(token: String?) {
        hostToken = token
        renewAt = null
        val claims = token?.let(Identity::claims) ?: return
        val exp = claims.optDouble("exp")
        if (claims.text("type") != "user" || exp.isNaN()) return
        val left = exp * 1000 - System.currentTimeMillis()
        renewAt = System.currentTimeMillis() + max(left - 300_000, left / 2).toLong()
    }

    /**
     * The socket token (authStore.js fetchToken): the custom login's as it is, else an identity token swapped at /member/token, else
     * the visitor's; minted ones reused while they last.
     */
    private suspend fun socketToken(fresh: Boolean): String? {
        val member = memberToken()
        if (member != null && Identity.claims(member)?.text("type") == "user") return member
        socketCache?.let { (token, of) -> if (!fresh && of == member && Identity.usable(token)) return token }
        val jkt = withContext(Dispatchers.IO) { Identity.jkt }
        if (member != null) {
            val (status, answer) = api("/v1/public/provider/$pid/member/token?jkt=$jkt", bearer = member)
            answer?.text("socket_token")?.let {
                socketCache = it to member
                return it
            }
            if (status != 401) return null
            // The identity was refused (expired, the provider's key renewed): the visitor's token then.
            if (stored == member) setStored(null) else setHost(null)
        }
        val token = api("/v1/public/provider/$pid/token?uid=${Identity.uid}&jkt=$jkt").second?.text("socket_token") ?: return null
        socketCache = token to null
        return token
    }

    /** The API, its status and its `data` block: GET, or a JSON POST with `body`. */
    private suspend fun api(path: String, bearer: String? = null, body: JSONObject? = null): Pair<Int, JSONObject?> {
        val request = Request.Builder().url("https://api.$domain$path")
        if (bearer != null) request.header("Authorization", "Bearer $bearer")
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        return withContext(Dispatchers.IO) {
            try {
                http.newCall(request.build()).execute().use { response ->
                    val json = try { JSONObject(response.body!!.string()) } catch (e: JSONException) { null }
                    response.code to json?.optJSONObject("data")
                }
            } catch (e: IOException) { 0 to null }
        }
    }

    // Socket frames

    private fun frame(frame: JSONObject) {
        val type = frame.text("type")
        val data = frame.optJSONObject("data")
        val call = data?.text("call_id")
        when {
            type == "auth:success" -> {
                visit()
                prepare()
            }
            type == "incoming_call" && widget == null -> if (call != null) ring(call, data)   // open, it rings in the widget's own call screen
            type == "call_ended" && call != null && call == ringCard?.callId -> stopRinging()
            // The agent gave up before the answer went through; `rejected` is the widget's own no, which it explains (the microphone).
            type == "call_ended" && call != null && call == callOpened && data.text("reason") !in listOf("answered_elsewhere", "rejected") -> callOver()
        }
        track(type, data)
    }

    /** Engage's `visit`: the screen and the device. No browser_name, and visible always: the socket closes in the background. */
    private fun visit() {
        if (!socket.connected) return
        val data = contact()
            .put("url", screen.url)
            .put("title", screen.title)
            .put("language", Locale.getDefault().toLanguageTag().substringBefore('-').lowercase())
            .put("timezone", TimeZone.getDefault().id)
            .put("platform", "Android")
            .put("device_type", if (Screens.app.resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "mobile")
            .put("visible", true)
            .put("page_load", pageLoad)
            .put("page_ago", (System.currentTimeMillis() - screen.shownAt) / 1000)
        pageLoad = false
        socket.send(JSONObject().put("action", "visit").put("data", data))
    }

    private val store by lazy { Screens.app.getSharedPreferences("webfon", Context.MODE_PRIVATE) }
    private fun kept() = JSONObject(store.getString("contact.$pid", null) ?: "{}")

    /**
     * The visitor's last call and chat with the agents (engage.js), off the native socket's frames, kept on the device: they ride
     * every visit and go on their own (last_contact) when either changes.
     */
    private fun track(type: String?, data: JSONObject?) {
        val now = System.currentTimeMillis() / 1000
        val kept = kept()
        val call = data?.text("call_id")
        val missed = call != null && kept.text("call_id") == call && kept.text("call_outcome") == "missed"
        val reason = data?.text("reason")
        when {
            // An agent's messages move it at most once a minute.
            type == "new_message" && data?.text("sender_type") in listOf("agent", "ai_agent") && now - kept.optLong("chat_at") >= 60 -> kept.put("chat_at", now)
            type == "incoming_call" && call != null && kept.text("call_id") != call -> kept.put("call_id", call).put("call_at", now).put("call_outcome", "missed")
            type == "call_ended" && missed && reason == "answered_elsewhere" -> kept.put("call_outcome", "answered")
            type == "call_ended" && missed && reason == "rejected" -> kept.put("call_outcome", "declined")
            else -> return
        }
        store.edit().putString("contact.$pid", kept.toString()).apply()
        socket.send(JSONObject().put("action", "last_contact").put("data", contact()))
    }

    /** How long ago, never a time: the device's clock may be wrong. */
    private fun contact(): JSONObject {
        val now = System.currentTimeMillis() / 1000
        val kept = kept()
        val data = JSONObject()
        kept.text("call_id")?.let { data.put("call_id", it).put("call_ago", max(0, now - kept.optLong("call_at"))).put("call_outcome", kept.text("call_outcome")) }
        if (kept.has("chat_at")) data.put("chat_ago", max(0, now - kept.optLong("chat_at")))
        return data
    }

    // Widget

    /** An event from the widget: the ones the SDK acts on, and the app's handler. */
    internal fun event(name: String, payload: JSONObject?) {
        if (name == "close") return if (widget?.live == true) minimize() else closeWidget()   // they tell the handler, whatever closed the widget
        if (name == "open") widget?.show()
        handler?.invoke(name, payload)
        if (name == "call_ended" && callOpened != null && payload?.text("call_id") == callOpened) callOver()
    }

    /**
     * The call the widget was opened for is over: an open widget closes itself, by the visitor's own way (a live chat goes on behind
     * the launcher), one still loading is closed.
     */
    private fun callOver() {
        callOpened = null
        if (widget?.opened == true) widget?.post(JSONObject().put("type", "close")) else if (minimized == null) closeWidget()
    }

    private fun minimize() {
        val widget = widget ?: return
        handler?.invoke("close", null)
        widget.opened = false
        minimized = widget
        widget.minimize { present(null) }
    }

    /** A widget's `state`: whether a chat is live is kept for the app's next start. */
    internal fun told(by: Widget) {
        store.edit().putBoolean("chat.$pid", by.chat).apply()
        if (minimized === by) return stateChanged()
        if (returning !== by) return
        if (!by.chat) {   // it ended meanwhile
            dropReturning()
            prepare()
        } else if (by.ongoing) {
            returning = null
            widget = by
            minimized = by
            by.goOn { present(null) }
            stateChanged()
        }
    }

    /**
     * A chat was live when the app was closed: its page loads again and goes on behind the launcher, as a site's widget does in a new
     * tab. Dropped in the background and when the visitor opens the widget meanwhile, whose own page resumes the chat. On an idle main
     * thread, as prepare().
     */
    private fun bringBack() = Looper.myQueue().addIdleHandler {
        if (known && Screens.inFront && widget == null && returning == null && store.getBoolean("chat.$pid", false)) {
            returning = (prepared ?: create())?.also { it.start(null, resume = true) }
            prepared = null
        }
        false
    }

    internal fun dropReturning() {
        returning?.destroy()
        returning = null
    }

    /** The minimized widget's call and chat: an agent's call rings on the native card, and once nothing is live it closes. */
    internal fun stateChanged() {
        val minimized = minimized ?: return
        val launcher = minimized.launcher ?: return   // still shrinking: told again after
        launcher.count = minimized.unread
        val call = minimized.ringing
        val id = call?.text("call_id")
        if (id != null) ring(id, call) else stopRinging()
        launcher.hidden = ringCard != null
        if (!minimized.live && call == null) closeWidget()
    }

    /**
     * Engage (its socket is connected): the next widget's page is loaded ahead and waits, so a call or `open()` shows the widget at
     * once. No widget runs in it. Dropped in the background, made again on the next connection or when the widget closes. When the
     * main thread is idle: a process's first web view takes it a while.
     */
    private fun prepare() = Looper.myQueue().addIdleHandler {
        if (socket.connected && widget == null && returning == null && prepared == null) prepared = create()
        false
    }

    internal fun discardPrepared() {
        prepared?.destroy()
        prepared = null
    }

    /** null on a phone whose WebView is missing, being updated or too old for the bridge: nothing opens there. */
    private fun create(): Widget? = try { Widget() } catch (e: RuntimeException) {
        Log.w("Webfon", "No WebView for the widget: $e")
        null
    }

    private fun ring(id: String, call: JSONObject) {
        if (!Screens.inFront) return   // a minimized widget's page may hear of one for a while yet: the card rings once the app is back
        ringCard?.let { if (it.callId == id) return it.last(call) }   // the socket reconnected mid-ring
        stopRinging()
        ringCard = RingCard(id, call, onDecline = {
            val minimized = minimized
            if (minimized != null) minimized.post(JSONObject().put("type", "decline"))
            else socket.send(JSONObject().put("action", "reject_call").put("data", JSONObject().put("call_id", id)))
            stopRinging()
        }, onAnswer = { present(call) }, onExpire = ::stopRinging)
    }

    private fun stopRinging() {
        ringCard?.dismiss()
        ringCard = null
        minimized?.launcher?.hidden = false
    }

    /**
     * Shows the widget; `ring`: the call the visitor answered on the ring card. Opened by `open()` while one rings, the call goes on
     * ringing in the widget.
     */
    private fun present(ring: JSONObject?) {
        stopRinging()
        if (widget != null && minimized == null) return
        if (ring != null) callOpened = ring.text("call_id")
        minimized?.let {
            minimized = null
            return it.restore(ring)
        }
        dropReturning()
        val next = prepared ?: create() ?: return
        prepared = null
        widget = next
        next.start(ring)
        next.open()
    }

    internal fun closeWidget() {
        if (widget?.opened == true) handler?.invoke("close", null)
        if (minimized != null) stopRinging()
        dropReturning()
        val closed = widget
        minimized = null
        widget = null
        callOpened = null
        closed?.close { prepare() }
    }
}
