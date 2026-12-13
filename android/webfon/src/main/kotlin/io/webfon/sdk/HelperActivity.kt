package io.webfon.sdk

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle

/**
 * What Android answers an activity alone: a permission, the file picker, a social login's browser tab. The widget is a window,
 * and the app's own activity is not ours to answer for, so this see-through one comes up over it and goes with the answer.
 *
 * Other apps can open it too, as the login comes back to its intent filter: it runs the errand the SDK waits for, whatever an
 * intent says, and closes without one (Android restarted the app meanwhile).
 */
internal class HelperActivity : Activity() {
    override fun onResume() {
        super.onResume()
        val errand = errand ?: return finish()
        if (!errand.started) {
            errand.started = true
            try { errand.run(this) } catch (e: ActivityNotFoundException) { answer(null) }
        } else if (errand.returns) answer(intent.takeIf { it.data != null })   // back from the tab: sent here, or it was closed
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<String>, results: IntArray) = answer(null)

    override fun onActivityResult(request: Int, result: Int, data: Intent?) = answer(if (result == RESULT_OK) data ?: Intent() else null)

    /** To the SDK while the activity is still there: a picked file is the activity's to read (Files.Pick). */
    private fun answer(result: Intent?) {
        val done = errand?.done
        errand = null
        finish()
        done?.invoke(result)
    }

    @Suppress("DEPRECATION")   // the one that older Androids have
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    /** `returns`: the answer comes as a new intent, not as a result. */
    private class Errand(val returns: Boolean = false, val run: (Activity) -> Unit, val done: (Intent?) -> Unit) {
        var started = false
    }

    companion object {
        private var errand: Errand? = null

        fun granted(permission: String) = Screens.app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

        /** Asks for the permissions not granted yet; `done`: whether all are. */
        fun permit(permissions: List<String>, done: (Boolean) -> Unit) {
            val missing = permissions.filterNot(::granted)
            if (missing.isEmpty()) return done(true)
            send(Errand(run = { it.requestPermissions(missing.toTypedArray(), 0) }) { done(permissions.all(::granted)) })
        }

        /** Opens `intent` for its result: null when the visitor left it. */
        fun ask(intent: Intent, done: (Intent?) -> Unit) = send(Errand(run = { it.startActivityForResult(intent, 0) }, done = done))

        /**
         * Opens `url` in a tab of the visitor's browser over the app, its sessions with it; `done`: the webfon-<pid>:// address it
         * came back at, null when the visitor closed the tab. An intent with a custom tab's one required extra: androidx.browser
         * would be one more line in every app.
         */
        fun browse(url: Uri, done: (Uri?) -> Unit) {
            val tab = Intent(Intent.ACTION_VIEW, url).putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            send(Errand(returns = true, run = { it.startActivity(tab) }) { done(it?.data) })
        }

        private fun send(next: Errand) {
            errand?.done?.invoke(null)   // one at a time: the one still open is given up
            errand = next
            val front = Screens.front
            if (front != null) front.startActivity(Intent(front, HelperActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
            else {
                errand = null
                next.done(null)
            }
        }
    }
}
