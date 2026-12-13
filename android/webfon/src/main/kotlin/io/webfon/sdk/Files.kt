package io.webfon.sdk

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

/**
 * What the visitor's camera takes for the chat: the file picker's camera writes it here, the web view reads it. A class of the
 * SDK's own, as the app may have a FileProvider too. Android starts a provider before the app's first screen, so the SDK starts
 * to follow the screens here: `Webfon.start` may come late and needs no context.
 */
internal class Files : FileProvider() {
    override fun onCreate(): Boolean {
        Screens.app = context!!.applicationContext as Application
        Screens.app.registerActivityLifecycleCallbacks(Screens)
        return super.onCreate()
    }

    /** The file picker of one attachment: any file, as the widget checks its type (a filter would hide .md and .mov files). */
    class Pick(camera: Boolean) {
        private val folder = File(Screens.app.cacheDir, "webfon").apply { mkdirs() }
        private val name = System.currentTimeMillis().toString()
        private val shots = listOf(File(folder, "$name.jpg"), File(folder, "$name.mp4"))

        val intent: Intent = Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), null)

        init {
            // One sent an hour ago is uploaded.
            folder.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 3_600_000 }?.forEach(File::delete)
            if (camera) intent.putExtra(
                Intent.EXTRA_INITIAL_INTENTS,
                arrayOf(
                    Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri(shots[0])),
                    Intent(MediaStore.ACTION_VIDEO_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri(shots[1])),
                )
            )
        }

        /** The file picked or taken; null when the picker was closed (`data` null). */
        fun result(data: Intent?): Uri? {
            val picked = data?.data ?: return data?.let { shots.find { shot -> shot.length() > 0 }?.let(::uri) }
            // Android lets the activity that asked read it, and that one closes now: the app itself, as the widget reads it on Send.
            try {
                Screens.app.grantUriPermission(Screens.app.packageName, picked, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) { /* not its to pass on: read at once or not at all */ }
            return picked
        }

        private fun uri(file: File) = getUriForFile(Screens.app, "${Screens.app.packageName}.webfon", file)
    }
}
