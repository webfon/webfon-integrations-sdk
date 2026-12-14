package io.webfon.sdk

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.core.graphics.PathParser
import androidx.core.view.ViewCompat
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

/**
 * The widget's launcher (App.vue, `cd-toggle`) over the app: a live call or chat whose widget the visitor closed. Its window
 * holds the widget's web view too, one CSS pixel large and running on: the page stays visible to Chromium there, so the
 * microphone, the camera and the sound go on, while it has no focus, so a message is not read. The visitor can drag it.
 */
@SuppressLint("ClickableViewAccessibility")   // Drag clicks the view itself
internal class Launcher(val web: View, private val position: String, color: Int, count: Int, onTap: () -> Unit) {
    private val icon = Icon(Screens.context, color).also { it.count = count }
    private val frame = object : FrameLayout(Screens.context) {
        override fun onInterceptTouchEvent(event: MotionEvent) = true   // the web view lies in its very middle: a tap there is no page's
    }
    private val overlay = Overlay(frame) { area ->
        center = rest(area, position)
        val half = Screens.dp(Icon.SIDE / 2)
        Rect((center.x - half).toInt(), (center.y - half).toInt(), (center.x + half).toInt(), (center.y + half).toInt())
    }

    /** Its middle on the screen. */
    var center = PointF()
        private set

    /** The widget's unread messages, as its own badge. */
    var count: Int
        get() = icon.count
        set(value) {
            icon.count = value
            ViewCompat.setStateDescription(frame, "$value")
        }

    /** It steps aside for an agent's ring card, as the widget's own does; the page runs on. */
    var hidden = false
        set(value) {
            field = value
            icon.visibility = if (value) View.INVISIBLE else View.VISIBLE
            overlay.touchable = !value
        }

    init {
        val speck = ceil(Screens.dp(1)).toInt()
        frame.addView(web, FrameLayout.LayoutParams(speck, speck, Gravity.CENTER))   // behind the icon
        frame.addView(icon)
        frame.setOnClickListener { onTap() }
        frame.setOnTouchListener(Drag())
        frame.contentDescription = "Webfon"
        Screens.add(overlay)
    }

    /** Gone, the web view out of it. */
    fun dismiss() {
        overlay.touchable = false
        frame.removeView(web)
        animate(200, step = { frame.alpha = 1 - it }) { overlay.dismiss() }
    }

    private inner class Drag : View.OnTouchListener {
        private val slop = ViewConfiguration.get(Screens.app).scaledTouchSlop
        private val grip = PointF()
        private val from = PointF()
        private var dragged = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    from.set(event.rawX, event.rawY)
                    grip.set(center.x - event.rawX, center.y - event.rawY)
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    dragged = dragged || hypot(event.rawX - from.x, event.rawY - from.y) > slop
                    if (dragged) {
                        dropped = PointF(event.rawX + grip.x, event.rawY + grip.y)
                        overlay.update()
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragged) view.performClick()
            }
            return true
        }
    }

    companion object {
        /** Where the visitor dragged it: it comes back there while the app runs. */
        private var dropped: PointF? = null

        /**
         * The middle of the widget's own launcher (App.vue, `cd-app`): 52 px, 12 from the sides and the top or bottom edge, or at
         * the safe area's.
         */
        fun spot(area: Area, position: String) = PointF(
            if (position.endsWith("left")) area.bars.left + Screens.dp(38) else area.width - area.bars.right - Screens.dp(38),
            if (position.startsWith("top")) max(Screens.dp(12), area.bars.top.toFloat()) + Screens.dp(26)
            else area.height - max(Screens.dp(12), area.bars.bottom.toFloat()) - Screens.dp(26),
        )

        /**
         * Where the visitor dragged it, inside the screen and off the keyboard; else the same spot, a bar's height off the edge.
         * Always: no view says where the bar of a Compose, React Native or Flutter app is.
         */
        fun rest(area: Area, position: String): PointF {
            val spot = dropped ?: spot(area, position).apply { y += Screens.dp(if (position.startsWith("top")) 88 else -88) }
            val edge = Screens.dp(34)
            val left = area.bars.left + edge
            val top = area.bars.top + edge
            return PointF(
                spot.x.coerceIn(left, max(left, area.width - area.bars.right - edge)),
                spot.y.coerceIn(top, max(top, area.height - max(area.bars.bottom, area.keyboard) - edge)),
            )
        }
    }
}

/** The launcher's drawing, App.vue's SVG: 52 dp wide, room around it for its shadow and the count's badge. */
internal class Icon(context: Context, color: Int) : View(context) {
    /** 1: the close cross of an open widget; 0: the chat icon of a closed one. They turn into each other as on the web. */
    var open = 0f
        set(value) {
            field = value
            invalidate()
        }

    var count = 0
        set(value) {
            field = value
            invalidate()
        }

    /** One of the SVG's 24 units: its paths are made this large, as Androids before 9 draw one scaled up in pixels. */
    private val unit = Screens.dp(52) / 24
    private val middle = 12 * unit
    private val back = Shape.back.times(unit)
    private val phone = Shape.phone.times(unit)
    private val near = Shape.near.times(unit)
    private val far = Shape.far.times(unit)
    private val cross = Shape.cross.times(unit)
    private val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; setShadowLayer(Screens.dp(2.5), 0f, Screens.dp(1), 0x38000000) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE }
    private val line = Paint(fill).apply { style = Paint.Style.STROKE }
    private val text = Paint(fill).apply { textSize = Screens.dp(12); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xFFEF4444.toInt() }

    /** Seconds into the waves' round; null: both stand drawn, the phone's animations are off. */
    private var clock: Float? = null
    private val waves = ValueAnimator.ofFloat(0f, ROUND).apply {
        duration = (ROUND * 1000).toLong()
        interpolator = LinearInterpolator()
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            clock = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onMeasure(width: Int, height: Int) = Screens.dp(SIDE).toInt().let { setMeasuredDimension(it, it) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()) waves.start()
    }

    override fun onDetachedFromWindow() {
        waves.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(Screens.dp(8), Screens.dp(8))
        part(canvas, 0f, 1 - 0.1f * open) { canvas.drawPath(back, brand) }
        val white = { share: Float -> Color.argb((255 * share).toInt(), 255, 255, 255) }
        if (open < 1) part(canvas, 90 * open, 0.85f * (1 - open / 2)) {
            fill.color = white(1 - open)
            canvas.drawPath(phone, fill)
            line.color = white(1 - open)
            line.strokeWidth = 1.3f * unit
            line.strokeCap = Paint.Cap.BUTT
            canvas.drawPath(near, line.apply { pathEffect = dash(6 * unit, 0.2f) })
            canvas.drawPath(far, line.apply { pathEffect = dash(8 * unit, 0.5f) })
        }
        if (open > 0) part(canvas, -90 * (1 - open), 0.4f + 0.6f * open) {
            line.color = white(open)
            line.strokeWidth = 1.2f * unit
            line.strokeCap = Paint.Cap.ROUND
            canvas.drawPath(cross, line.apply { pathEffect = null })
        }
        canvas.restore()
        if (count > 0) drawBadge(canvas)
    }

    private inline fun part(canvas: Canvas, turn: Float, scale: Float, draw: () -> Unit) {
        canvas.save()
        canvas.rotate(turn, middle, middle)
        canvas.scale(scale, scale, middle, middle)
        draw()
        canvas.restore()
    }

    /** An arc beside the handset, drawn and wiped from its middle: the SVG's own dash animation. */
    private fun dash(length: Float, begin: Float): DashPathEffect? {
        val round = ((clock ?: return null) - begin).mod(ROUND) / ROUND
        val hidden = when {
            round < 0.3f -> 1 - round / 0.3f
            round < 0.6f -> round / 0.3f - 1
            else -> 1f
        }
        return DashPathEffect(floatArrayOf(length, length), length * hidden)
    }

    private fun drawBadge(canvas: Canvas) {
        val label = "$count"
        val height = Screens.dp(21)
        val width = max(height, text.measureText(label) + Screens.dp(12))
        val right = Screens.dp(8 + 56)
        val top = Screens.dp(4)
        canvas.drawRoundRect(right - width, top, right, top + height, height / 2, height / 2, badge)
        canvas.drawText(label, right - width / 2, top + height / 2 - (text.ascent() + text.descent()) / 2, text)
    }

    companion object {
        const val SIDE = 68f
        private const val ROUND = 2.7f
    }
}

/** A round button with one of the launcher's shapes on it: the ring card's two, and the way out of a widget that does not load. */
internal class Glyph(
    context: Context, private val side: Int, color: Int, shape: Path, private val turn: Float = 0f, stroke: Float = 0f,
    ink: Int = Color.WHITE, label: String, onTap: () -> Unit,
) : View(context) {
    private val unit = Screens.dp(side * 0.46f) / 24
    private val shape = shape.times(unit)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = ink
        if (stroke > 0) {
            style = Paint.Style.STROKE
            strokeWidth = stroke * unit
            strokeCap = Paint.Cap.ROUND
        }
    }

    init {
        background = RippleDrawable(
            ColorStateList.valueOf(0x33000000), ShapeDrawable(OvalShape()).apply { paint.color = color }, ShapeDrawable(OvalShape()),
        )
        contentDescription = label
        setOnClickListener { onTap() }
    }

    override fun onMeasure(width: Int, height: Int) = Screens.dp(side).toInt().let { setMeasuredDimension(it, it) }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, height / 2f)
        canvas.rotate(turn)
        canvas.translate(-12 * unit, -12 * unit)
        canvas.drawPath(shape, ink)
    }
}

/** The widget's own drawings, in their SVGs' 24 units: the launcher's (App.vue), the handset and the cross (AppIcon.vue). */
internal object Shape {
    val back = path(
        "M12.001,0C9.212,0 6.859,2.228 6.621,5.094C6.221,4.998 5.812,4.949 5.401,4.949" +
            "C5.401,4.949 5.4,4.949 5.4,4.949C2.438,4.949 0,7.463 0,10.518C0,12.735 1.284,14.749 3.258,15.629" +
            "C2.775,16.481 2.521,17.45 2.521,18.437C2.522,21.491 4.959,24.004 7.921,24.004" +
            "C9.518,24.004 11.036,23.273 12.061,22.011C13.086,23.272 14.603,24.001 16.199,24.001" +
            "C19.161,24.001 21.599,21.488 21.599,18.433C21.599,17.469 21.356,16.521 20.894,15.683" +
            "C22.789,14.768 24.004,12.796 24.004,10.639C24.004,7.585 21.567,5.071 18.604,5.071" +
            "C18.195,5.071 17.788,5.12 17.389,5.214C17.209,2.299 14.834,0.001 12.001,0Z"
    )
    val phone = path(
        "M8.811,16.277C10.693,17.927 12.934,19.148 14.687,19.033C15.476,18.981 16.148,18.66 16.664,18.013" +
            "C16.964,17.631 17.138,17.196 17.111,16.781C17.091,16.475 16.955,16.189 16.649,16.001L14.691,14.792" +
            "C14.391,14.615 14.146,14.533 13.926,14.547C13.645,14.566 13.411,14.741 13.148,15.034L12.742,15.49" +
            "C12.685,15.557 12.604,15.597 12.517,15.604C12.419,15.61 12.331,15.579 12.262,15.553" +
            "C11.876,15.376 11.191,14.862 10.547,14.303C9.909,13.744 9.31,13.133 9.09,12.767" +
            "C9.042,12.695 9.014,12.612 9.007,12.526C9.001,12.447 9.02,12.366 9.083,12.294L9.481,11.82" +
            "C9.738,11.521 9.881,11.266 9.863,10.985C9.848,10.765 9.735,10.533 9.514,10.259L8.078,8.494" +
            "C7.845,8.215 7.538,8.106 7.208,8.128C6.804,8.154 6.395,8.365 6.063,8.737" +
            "C5.508,9.345 5.291,10.064 5.342,10.84C5.458,12.594 6.936,14.633 8.811,16.277"
    )
    val near = path("M13.978,10.692C13.555,10.314 13.058,10.013 12.518,9.801M13.978,10.692C14.392,11.055 14.748,11.502 15.019,11.993")
    val far = path("M15.35,9.116C14.506,8.375 13.469,7.862 12.332,7.642M15.35,9.116C16.187,9.857 16.831,10.81 17.19,11.901")
    val cross = path("M9.57,10.57L14.43,15.43M14.43,10.57L9.57,15.43")
    val handset = path(
        "M19.4 15.4c-1.1 0-2.2-.2-3.2-.5-.5-.2-1.1 0-1.5.4l-1.4 1.8c-2.5-1.2-4.3-3-5.5-5.5l1.8-1.4c.4-.4.6-1 .4-1.5-.3-1-.5-2.1-.5-3.2 " +
            "0-.8-.6-1.4-1.4-1.4H5.1c-.8 0-1.6.5-1.6 1.4 0 9.1 7.4 16.5 16.5 16.5.9 0 1.4-.8 1.4-1.6v-3c0-.8-.6-1.4-1.4-1.4Z"
    )
    val close = path("M6 6l12 12M18 6L6 18")

    private fun path(d: String) = PathParser.createPathFromPathData(d)
}

/** The path with its units this many pixels large. */
private fun Path.times(unit: Float) = Path().also { it.addPath(this, Matrix().apply { setScale(unit, unit) }) }
