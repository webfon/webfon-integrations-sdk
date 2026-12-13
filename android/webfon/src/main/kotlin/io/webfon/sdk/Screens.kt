package io.webfon.sdk

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.ContextThemeWrapper

/** Something of the SDK's over the app's screen in front: it goes along to the next one. */
internal interface Guest {
    fun follow(host: Activity)

    /** That screen is going, on a turn of the phone too, and takes its windows with it. */
    fun leave(host: Activity)
}

/** The app's own screens: the one in front, and whether the app is. Told of every one, from the first (Files). */
internal object Screens : Application.ActivityLifecycleCallbacks {
    lateinit var app: Application

    /** For the SDK's own views: the phone's look, whatever the app's theme makes of a plain view. */
    val context by lazy { ContextThemeWrapper(app, android.R.style.Theme_DeviceDefault) }

    /** One of the app's screens is started. */
    var inFront = false
        private set

    /** The app's screen the visitor sees, or saw last. */
    var front: Activity? = null
        private set
    private var started = 0
    private val guests = mutableSetOf<Guest>()

    fun dp(value: Number) = value.toFloat() * app.resources.displayMetrics.density

    /** The theme of the app's screen in front, which may not be the phone's. */
    fun night(context: Context = front ?: app) =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Over the screen in front now, or the next to come. */
    fun add(guest: Guest) {
        guests += guest
        front?.takeUnless(Activity::isFinishing)?.let(guest::follow)
    }

    fun remove(guest: Guest) {
        guests -= guest
    }

    override fun onActivityStarted(activity: Activity) {
        started++
        if (inFront) return
        inFront = true
        Webfon.entered()
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity is HelperActivity) return
        front = activity
        guests.toList().forEach { it.follow(activity) }
    }

    override fun onActivityStopped(activity: Activity) {
        started--
        if (started > 0 || activity.isChangingConfigurations) return   // the phone was turned: the screen starts again
        inFront = false
        Webfon.left()
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (front === activity) front = null
        guests.toList().forEach { it.leave(activity) }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
}
