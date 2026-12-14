package io.webfon.sdk

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.annotation.RequiresApi
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.webkit.WebViewCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.SecureRandom
import kotlin.math.max

/**
 * The widget's web view (app.html) over the app, which frosts behind it once the widget is in place. A window of the SDK's on the
 * app's screen in front, not an activity: the app's screens stay live under it, as under a dialog of their own, and in a live call
 * the web view can leave it for the launcher's window, its page running on (minimize). Back is the widget's close button.
 * The bridge (webfon-app frontend/assets/client/AGENTS.md, Mobile SDK page) answers the page from the assets origin's main frame
 * alone.
 */
internal class Widget : Guest {
    /** The web view's: the screen it is on, where its own popups open. */
    private val context = MutableContextWrapper(Screens.app)
    private var web = webView()

    /** The web view's place: shrunk into the widget's launcher until the widget opens, and when it closes (zoom). */
    private val stage = FrameLayout(Screens.context).apply { addView(web) }

    /** A widget that is late (showLoading), and for good if its page never loads: the wait, and the way out of it. */
    private val spinner = ProgressBar(Screens.context).apply { indeterminateTintList = ColorStateList.valueOf(GRAY) }
    private val close = Glyph(
        Screens.context, 32, 0x33808080, Shape.close, stroke = 3f, ink = GRAY, label = Screens.app.getString(android.R.string.cancel),
    ) { Webfon.closeWidget() }
    private val root = FrameLayout(Screens.context).apply {
        addView(stage)
        addView(spinner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        addView(close, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.RIGHT))
        spinner.visibility = View.GONE
        close.visibility = View.GONE
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> fit(insets) }
    }
    private val glass = ColorDrawable(Color.TRANSPARENT)

    /** How much of the glass is there, 0 to 1. */
    private var frost = 0f
    private var host: Activity? = null
    private var dialog: Dialog? = null
    private var closing = false
    private var late: Job? = null

    /** The app's handler heard `open`: it hears `close` too. */
    var opened = false

    /**
     * The page's `state`: a call or a chat is live, a call alone, and the agent's call ringing in it, with what is left of its 30 s. A
     * page that slept with the app still tells one that is over.
     */
    var live = false
        private set
    private var call = false

    /** A chat alone, also one the page only remembers; `ongoing`: the server says it goes on. */
    var chat = false
        private set
    var ongoing = false
        private set
    var unread = 0
        private set
    val ringing: JSONObject? get() {
        val left = 30 - (SystemClock.elapsedRealtime() - toldAt) / 1000.0
        return if (left > 0) told?.put("ring_timeout", left) else null
    }
    private var told: JSONObject? = null
    private var toldAt = 0L
    private var position = ""
    private var color = 0

    /** The panel's theme, the app's until the page says it. */
    private var dark: Boolean? = null
    private var typing = false

    /** The widget's place over the app, its page running on (minimize). */
    var launcher: Launcher? = null
        private set

    /** The launcher's drawing while the widget shrinks into it or grows out of it, over the widget's own. */
    private var icon: Icon? = null
    private var moves = listOf<ValueAnimator>()
    private var handover: Job? = null

    /** The page waits at `init`, its files downloaded and no widget running, until it is shown (Webfon.prepare). */
    private var held = true
    private var heldInit: Any? = null

    /** The agent's call the visitor answered on the ring card: the widget opens on its call screen, answering it. */
    private var ring: JSONObject? = null

    /** The widget opens nothing: it brings a live chat back (Webfon.bringBack). */
    private var resume = false

    @SuppressLint("SetJavaScriptEnabled")
    private fun webView() = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false   // the ring plays without a tap
        settings.textZoom = minOf(settings.textZoom, 120)   // the phone's font size, as far as the widget's layout takes it
        settings.offscreenPreRaster = true   // whole while it grows out of the launcher: Chromium draws what shows, a speck at first
        setBackgroundColor(Color.TRANSPARENT)   // the page is see-through: the glass shows around the widget
        alpha = 0f   // until the widget opens
        webViewClient = Client()
        webChromeClient = Chrome()
        WebViewCompat.addWebMessageListener(this, "webfonBridge", setOf("https://assets.${Webfon.domain}")) { _, message, _, main, _ ->
            if (main) message.data?.let { receive(JSONObject(it)) }
        }
        loadUrl("https://assets.${Webfon.domain}/app?pid=${Webfon.pid}")
    }

    // Window

    /** Over the app's screen in front, or the next one if there is none. */
    fun open() {
        Screens.add(this)
        late = scope.launch {
            delay(400)
            showLoading()
        }
    }

    override fun follow(host: Activity) {
        if (this.host === host || closing) return
        detach()
        this.host = host
        context.baseContext = host
        dialog = object : Dialog(host, R.style.WebfonWindow) {
            @Deprecated("Deprecated in Java")
            override fun onBackPressed() {
                // A widget that is not there yet cannot close itself.
                if (web.alpha == 0f) Webfon.closeWidget() else post(JSONObject().put("type", "close"))
            }
        }.apply {
            setContentView(root)
            fill(window!!)
            show()
        }
        tint()
        web.requestFocus()   // the page reads a message as seen only with the focus
    }

    /** The whole screen, under the system's bars too. */
    @Suppress("DEPRECATION")   // the keyboard's inset before Android 11
    private fun fill(window: Window) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        window.setBackgroundDrawable(glass)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    override fun leave(host: Activity) {
        if (this.host === host) detach()
    }

    private fun detach() {
        (root.parent as? ViewGroup)?.removeView(root)
        dialog?.dismiss()
        dialog = null
        host = null
        context.baseContext = Screens.app
    }

    /**
     * The web view ends above the keyboard, and between the sides' bars in landscape; at the top and the bottom edge the widget
     * keeps its content off the bars itself (its safe-area insets), but for an old web view, which stays between them. The page hears
     * of the keyboard: its footer goes while it is up.
     */
    private fun fit(insets: WindowInsetsCompat): WindowInsetsCompat {
        val bars = insets.getInsets(Type.systemBars() or Type.displayCutout())
        val keyboard = insets.getInsets(Type.ime()).bottom
        val (top, bottom) = if (tellsInsets) 0 to 0 else bars.top to bars.bottom
        if (web.parent === stage) web.layoutParams =
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(bars.left, top, bars.right, max(bottom, keyboard)) }
        close.layoutParams = (close.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = bars.top + Screens.dp(12).toInt()
            rightMargin = bars.right + Screens.dp(12).toInt()
        }
        if (typing != keyboard > 0) {
            typing = keyboard > 0
            post(JSONObject().put("type", "keyboard").put("open", typing))
        }
        // What is left of them to the web view: it would make room for the keyboard once more.
        return WindowInsetsCompat.Builder(insets)
            .setInsets(Type.systemBars(), Insets.of(0, bars.top, 0, if (typing) 0 else bars.bottom))
            .setInsets(Type.displayCutout(), Insets.NONE)
            .setInsets(Type.ime(), Insets.NONE)
            .build()
    }

    // Look

    /** No widget to show yet: the app frosts under a spinner and a close button. */
    private fun showLoading() {
        frost(true)
        for (view in listOf(spinner, close)) {
            view.alpha = 1f   // after a calm()
            view.visibility = View.VISIBLE
        }
    }

    /** After the widget, not before it: an app frosted with nothing over it yet reads as frozen. */
    private fun frost(on: Boolean) {
        val from = frost
        val to = if (on) 1f else 0f
        if (from != to) animate(250, step = {
            frost = from + (to - from) * it
            tint()
        })
    }

    /** The glass and the bars' icons, in the widget's theme. The same tint with the blur or without it (before Android 12, or off). */
    private fun tint() {
        val window = dialog?.window ?: return
        val dark = dark ?: Screens.night()
        glass.color = Color.argb((TINT * frost).toInt(), if (dark) 24 else 246, if (dark) 24 else 246, if (dark) 27 else 248)
        if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius((Screens.dp(24) * frost).toInt())
        WindowCompat.getInsetsController(window, root).run {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    private fun calm() {
        late?.cancel()
        frost(false)
        for (view in listOf(spinner, close)) animate(250, step = { view.alpha = minOf(view.alpha, 1 - it) })
    }

    /** The widget grows out of the middle of its launcher, or shrinks into it. */
    private fun zoom(open: Boolean, done: () -> Unit) {
        val spot = Launcher.spot(Area.of(root), position)
        stage.pivotX = spot.x
        stage.pivotY = spot.y
        move(350, { scale(if (open) it else 1 - it) }, done)
    }

    private fun scale(share: Float) {
        stage.scaleX = 0.01f + 0.99f * share
        stage.scaleY = stage.scaleX
        stage.alpha = if (share > 0) 1f else 0f   // no speck beside an icon on its way
    }

    private fun move(duration: Long, step: (Float) -> Unit, done: () -> Unit = {}) {
        moves += animate(duration, step = step, done = done)
    }

    private fun stop() {
        handover?.cancel()
        moves.forEach(ValueAnimator::cancel)
        moves = emptyList()
    }

    /** The widget opened (its `open`): the first time, and after a reload. */
    fun show() {
        opened = true
        if (web.alpha != 0f) return
        web.alpha = 1f
        scale(0f)
        zoom(true) { frost(true) }
    }

    // Opening and closing

    fun close(done: () -> Unit) {
        closing = true
        quiet()
        stop()
        val end = {
            launcher?.dismiss()
            Screens.remove(this)
            detach()
            destroy()
            done()
        }
        if (launcher != null) return end()
        calm()
        zoom(false, end)
    }

    fun destroy() {
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    /**
     * The visitor closed the widget during a live call or chat: it shrinks into its launcher, the cross of the widget's own turning
     * into the chat icon, which moves to its place over the app. There the launcher's own window takes over, with the web view.
     */
    fun minimize(onTap: () -> Unit) {
        stop()
        calm()
        val area = Area.of(root)
        val icon = icon ?: draw(Launcher.spot(area, position), 1f)
        icon.count = unread
        turn(icon, 0f)
        zoom(false) {
            slide(icon, Launcher.rest(area, position)) {
                launch(onTap)
                handover = scope.launch {
                    delay(100)   // the launcher is drawn by now, where the icon is
                    Screens.remove(this@Widget)
                    detach()
                    root.removeView(icon)
                    this@Widget.icon = null
                }
                Webfon.stateChanged()   // what changed meanwhile
            }
        }
    }

    private fun launch(onTap: () -> Unit) {
        stage.removeView(web)
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        launcher = Launcher(web, position, color, unread, onTap)
    }

    /** A page brought back (Webfon.bringBack), its chat going on: behind the launcher, as if the visitor had closed the widget just now. */
    fun goOn(onTap: () -> Unit) {
        web.alpha = 1f
        scale(0f)
        launch(onTap)
    }

    /** Opens it again, from its launcher; `ring`: answering the call the visitor took on the ring card. */
    fun restore(ring: JSONObject?) {
        stop()
        val launcher = launcher
        if (launcher != null) {   // else it is still shrinking, and never left
            this.launcher = null
            launcher.dismiss()
            web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            stage.addView(web, MATCH_PARENT, MATCH_PARENT)
            if (icon == null) draw(launcher.center, 0f)
            Screens.add(this)
        }
        post(JSONObject().put("type", "open").put("ring", ring ?: JSONObject.NULL))
        // Once this window is laid out, the web view with it.
        root.post {
            val icon = icon ?: return@post
            icon.count = 0
            slide(icon, Launcher.spot(Area.of(root), position)) {
                turn(icon, 1f)
                zoom(true) {
                    root.removeView(icon)
                    this.icon = null
                    frost(true)
                }
            }
        }
    }

    private fun draw(center: PointF, open: Float) = Icon(Screens.context, color).also {
        icon = it
        it.open = open
        place(it, center)
        root.addView(it, WRAP_CONTENT, WRAP_CONTENT)
    }

    private fun place(icon: Icon, center: PointF) {
        icon.translationX = center.x - Screens.dp(Icon.SIDE / 2)
        icon.translationY = center.y - Screens.dp(Icon.SIDE / 2)
    }

    private fun turn(icon: Icon, open: Float) {
        val from = icon.open
        move(250, { icon.open = from + (open - from) * it })
    }

    private fun slide(icon: Icon, to: PointF, done: () -> Unit) {
        val from = PointF(icon.translationX + Screens.dp(Icon.SIDE / 2), icon.translationY + Screens.dp(Icon.SIDE / 2))
        move(250, { place(icon, PointF(from.x + (to.x - from.x) * it, from.y + (to.y - from.y) * it)) }, done)
    }

    // Page

    /** The widget starts, on the call `ring` if one was answered: at once on a page that asked, else when it does. */
    fun start(ring: JSONObject?, resume: Boolean = false) {
        held = false
        this.ring = ring
        this.resume = resume
        heldInit?.let(::answerInit)
        heldInit = null
    }

    private fun answerInit(id: Any) {
        scope.launch {
            val jwk = withContext(Dispatchers.IO) { Identity.jwk }
            val result = JSONObject().put("app", "android").put("jwk", JSONObject(jwk)).put("webviewMediaUpload", true)
                .put("webviewScreenShare", false).put("ring", ring).put("resume", resume)
            ring = null   // once: a reload opens the home page
            resume = false
            post(JSONObject().put("id", id).put("result", result))
        }
    }

    /** A message to the page: `webfonReceive(<JSON literal>)`. */
    fun post(message: JSONObject) = web.evaluateJavascript("webfonReceive($message)", null)

    private fun receive(body: JSONObject) {
        val id = body.opt("id")
        when (body.text("type")) {
            "init" -> if (held) heldInit = id else answerInit(id!!)
            "sign" -> scope.launch {
                val signature = withContext(Dispatchers.IO) { try { Identity.sign(body.getString("input")) } catch (e: Exception) { null } }
                post(JSONObject().put("id", id).put(if (signature == null) "error" else "result", signature ?: "sign_failed"))
            }
            "token" -> scope.launch { post(JSONObject().put("id", id).put("result", Webfon.memberToken() ?: JSONObject.NULL)) }
            "state" -> {
                live = body.optBoolean("live")
                call = body.optBoolean("call")
                chat = body.optBoolean("chat")
                ongoing = body.optBoolean("open")
                unread = body.optInt("unread")
                val ring = body.optJSONObject("ring")
                if (ring?.text("call_id") != told?.text("call_id")) toldAt = SystemClock.elapsedRealtime()
                told = ring
                position = body.text("position") ?: ""
                color = color(body.text("color") ?: "")
                CallService.update(call)
                Webfon.told(this)
            }
            "theme" -> {
                dark = body.optBoolean("dark")
                tint()
            }
            "ready" -> {
                late?.cancel()
                spinner.visibility = View.GONE
                close.visibility = View.GONE
            }
            "auth" -> Webfon.adopt(body.text("token"))
            "oauth" -> body.text("url")?.let(::signIn)
            "link" -> body.text("url")?.let(::openLink)
            "event" -> Webfon.event(body.text("name") ?: "", body.optJSONObject("payload"))
        }
    }

    /** In the app it belongs to: the browser, the dialer, the mail. This app itself: the widget makes way, as by its close button. */
    private fun openLink(url: String) {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        if (link.resolveActivity(Screens.app.packageManager)?.packageName == Screens.app.packageName) post(JSONObject().put("type", "close"))
        try { Screens.front?.startActivity(link) } catch (e: RuntimeException) { /* no app for it, or one that takes it from no other */ }
    }

    /**
     * Social login in the visitor's browser (Google refuses embedded web views): the API's start address with a PKCE-like
     * challenge, back at webfon-<pid>://oauth?code=; the code and its verifier, which never leaves the app, become the identity
     * token, then the page reloads as the member. Closed or failed: nothing changes.
     */
    private fun signIn(link: String) {
        val start = Uri.parse(link)
        if (start.scheme != "https" || start.host != "api.${Webfon.domain}") return
        val verifier = Identity.b64url(ByteArray(32).also(SecureRandom()::nextBytes))
        val url = start.buildUpon().appendQueryParameter("return", "app")
            .appendQueryParameter("challenge", Identity.b64url(Identity.sha256(verifier))).build()
        HelperActivity.browse(url) { back ->
            val code = back?.takeIf(Uri::isHierarchical)?.getQueryParameter("code")   // another app may send any address
            if (code != null) scope.launch { if (Webfon.exchange(code, verifier)) reload { web.reload() } }
        }
    }

    /** The page is gone, its call with it. */
    private fun quiet() {
        live = false
        call = false
        CallService.update(false)
    }

    /** The page again, as at the first opening: it says its state anew. */
    private fun reload(load: () -> Unit) {
        quiet()
        load()
        web.alpha = 0f
        showLoading()
    }

    private inner class Client : WebViewClient() {
        /** The page's process crashed or was killed for its memory: its web view is of no use any more. */
        @RequiresApi(26)   // older Androids have no process of its own for the page
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (held) Webfon.discardPrepared()
            else if (Webfon.returning === this@Widget) Webfon.dropReturning()
            else if (Webfon.minimized === this@Widget) Webfon.closeWidget()
            else if (view === web && !closing) reload {
                destroy()
                web = webView()
                stage.addView(web)
                ViewCompat.requestApplyInsets(root)
            }
            return true   // Android would close the app
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            // A page that never came: the next open loads its own, the app's next return a live chat's.
            if (request.isForMainFrame) scope.launch(Dispatchers.Main) {
                if (held) Webfon.discardPrepared() else if (Webfon.returning === this@Widget) Webfon.dropReturning()
            }
        }
    }

    private inner class Chrome : WebChromeClient() {
        /** Calls: the microphone and the camera for the widget's own origin, once the visitor allowed them to the app. */
        override fun onPermissionRequest(request: PermissionRequest) {
            val permissions = request.resources.mapNotNull {
                when (it) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                    else -> null
                }
            }
            if (request.origin.host != "assets.${Webfon.domain}" || permissions.isEmpty()) return request.deny()
            HelperActivity.permit(permissions) { granted ->
                if (granted) request.grant(request.resources) else request.deny()
                CallService.update(call)   // the microphone it needs may be there now
            }
        }

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            // The app declares the camera, so Android wants it allowed before the picker may offer it.
            HelperActivity.permit(listOf(Manifest.permission.CAMERA)) { camera ->
                val pick = Files.Pick(camera)
                // Always an answer, a closed picker's too (null): without one the widget's button opens nothing any more.
                HelperActivity.ask(pick.intent) { data -> callback.onReceiveValue(pick.result(data)?.let { arrayOf(it) }) }
            }
            return true
        }

        /** None: Android would draw a grey play button over a call's video until its first frame. */
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    private companion object {
        /** A web view tells its page what the system's bars cover since version 136; Android 7 has none that new. */
        val tellsInsets by lazy {
            (WebViewCompat.getCurrentWebViewPackage(Screens.app)?.versionName?.substringBefore('.')?.toIntOrNull() ?: 0) >= 136
        }
        const val GRAY = 0xFF8E8E93.toInt()
        const val TINT = 0.72f * 255

        /** The panel's brand color: #rgb or #rrggbb. */
        fun color(hex: String): Int {
            val digits = hex.removePrefix("#").let { if (it.length == 3) it.map { digit -> "$digit$digit" }.joinToString("") else it }
            return (digits.toIntOrNull(16) ?: 0) or 0xFF000000.toInt()
        }
    }
}
