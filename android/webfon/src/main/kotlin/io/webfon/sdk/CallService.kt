package io.webfon.sdk

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps the microphone on while a call goes on and the app is in the background: Android mutes an app that left the screen,
 * unless a service of this type runs that started while it was still there. So it starts with the call, not with its answer:
 * a visitor may wait in the queue in another app. Only in an app that declares FOREGROUND_SERVICE_MICROPHONE: Google Play asks
 * its maker to show what it is for, so the SDK does not bring it.
 */
internal class CallService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = applicationInfo.loadLabel(packageManager)
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName(name).build()
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.webfon_call)
            .setContentTitle(name)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(open)
            .build()
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: RuntimeException) { stopSelf() }   // the app left the screen meanwhile: the call goes on without it
        return START_NOT_STICKY
    }

    /** The visitor swiped the app away: the call ends with it. */
    override fun onTaskRemoved(intent: Intent?) = Webfon.closeWidget()

    companion object {
        private const val CHANNEL = "webfon_call"
        private const val NOTIFICATION = 0x57464E   // beside the app's own

        private val declared by lazy {
            Screens.app.packageManager.getPackageInfo(Screens.app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions
                ?.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE") == true
        }
        private var on = false

        /** `call`: one is live in the widget. Told again once the microphone is granted: the service may not start without it. */
        fun update(call: Boolean) {
            if (call == on || call && !(declared && HelperActivity.granted(Manifest.permission.RECORD_AUDIO))) return
            val service = Intent(Screens.app, CallService::class.java)
            on = try {
                if (call) Screens.app.startService(service) != null else { Screens.app.stopService(service); false }
            } catch (e: IllegalStateException) { false }   // the app is not in front
        }
    }
}
