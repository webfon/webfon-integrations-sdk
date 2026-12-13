package io.webfon.sdk

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.animation.PathInterpolator
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type

/** A window's size and what covers its edges: the system's bars and the camera's cutout, and the keyboard. */
internal data class Area(val width: Int, val height: Int, val bars: Insets, val keyboard: Int) {
    companion object {
        fun of(view: View): Area {
            val insets = ViewCompat.getRootWindowInsets(view)
            return Area(view.width, view.height, insets?.getInsets(Type.systemBars() or Type.displayCutout()) ?: Insets.NONE, insets?.getInsets(Type.ime())?.bottom ?: 0)
        }
    }
}

/**
 * A small window over the app's screen in front, its view's alone (the launcher, the ring card): the focus, the keyboard and the
 * touches beside it stay the app's. `place`: where it goes on that screen, asked again when the screen's area changes.
 */
internal class Overlay(private val view: View, private val place: (Area) -> Rect) : Guest, ViewTreeObserver.OnPreDrawListener {
    private val params = LayoutParams(
        0, 0, LayoutParams.TYPE_APPLICATION,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_HARDWARE_ACCELERATED or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        // Placed on the whole screen, the bars' and the cutout's part too.
        if (Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    private var host: Activity? = null
    private var area: Area? = null

    /** Out of the way: its touches are the app's too. */
    var touchable = true
        set(value) {
            field = value
            params.flags = if (value) params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv() else params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
            update()
        }

    override fun follow(host: Activity) {
        if (this.host === host) return
        this.host?.let(::leave)
        this.host = host
        // Each frame of the screen under it: its size, its bars and its keyboard, whatever the app makes of them.
        host.window.decorView.viewTreeObserver.addOnPreDrawListener(this)
        onPreDraw()
    }

    override fun leave(host: Activity) {
        if (this.host !== host) return
        host.window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
        if (view.parent != null) host.windowManager.removeViewImmediate(view)
        params.token = null   // the window manager's, of this screen: the next one's goes in as it is added there
        this.host = null
        area = null
    }

    override fun onPreDraw(): Boolean {
        val screen = host?.window?.decorView ?: return true
        if (screen.width == 0) return true   // a new screen: at its first frame
        val now = Area.of(screen)
        if (now != area) {
            area = now
            update()
        }
        return true
    }

    /** Its place again. */
    fun update() {
        val spot = place(area ?: return)
        params.x = spot.left
        params.y = spot.top
        params.width = spot.width()
        params.height = spot.height()
        val windows = host!!.windowManager
        if (view.parent == null) windows.addView(view, params) else windows.updateViewLayout(view, params)
    }

    fun dismiss() {
        Screens.remove(this)
        host?.let(::leave)
    }
}

private val ease = PathInterpolator(0.4f, 0f, 0.2f, 1f)

/** `step` from 0 to 1, then `done`, which a cancelled one never reaches. Off any view: one in no window animates nothing. */
internal fun animate(duration: Long, delay: Long = 0, step: (Float) -> Unit, done: () -> Unit = {}): ValueAnimator =
    ValueAnimator.ofFloat(0f, 1f).apply {
        this.duration = duration
        startDelay = delay
        interpolator = ease
        addUpdateListener { step(it.animatedValue as Float) }
        addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) { if (!cancelled) done() }
        })
        start()
    }
