package io.webfon.sdk

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import java.io.IOException

/** src/NativeWebfon.ts on Android. React Native calls it off the main thread; what it keeps is the main thread's, as all of the SDK's. */
class WebfonModule(context: ReactApplicationContext) : NativeWebfonSpec(context) {
    /** The `getToken`s the app's JavaScript has not answered yet; null once that JavaScript is gone. */
    private var asked: MutableMap<Int, CompletableDeferred<String?>>? = mutableMapOf()
    private var last = 0

    override fun start(providerId: String, domain: String, login: Boolean) {
        Webfon.domain = domain
        Webfon.onEvent { name, payload ->
            if (asked != null) emitOnWidget(Arguments.createMap().apply {
                putString("name", name)
                putString("payload", payload?.toString())
            })
        }
        Webfon.start(providerId, if (login) ::ask else null)
    }

    private suspend fun ask(jkt: String): String? {
        val asked = asked ?: throw gone()
        val id = ++last
        val answer = CompletableDeferred<String?>()
        asked[id] = answer
        emitOnToken(Arguments.createMap().apply {
            putInt("id", id)
            putString("jkt", jkt)
        })
        return answer.await()
    }

    override fun token(id: Double, token: String?, failed: Boolean) {
        scope.launch {
            val answer = asked?.remove(id.toInt())
            if (failed) answer?.completeExceptionally(IOException("The app's getToken threw")) else answer?.complete(token)
        }
    }

    override fun setScreen(title: String, url: String?) = Webfon.setScreen(title, url)
    override fun open() = Webfon.open()
    override fun logout() = Webfon.logout()

    /** The app's JavaScript is gone, on a reload: what waits for it fails, so the member stays as they were. */
    override fun invalidate() {
        scope.launch {
            asked?.values?.forEach { it.completeExceptionally(gone()) }
            asked = null
        }
    }

    private fun gone() = IOException("The app's JavaScript is gone")
}

/** Where React Native's autolinking looks for it: the package of the library's namespace. */
class WebfonPackage : BaseReactPackage() {
    override fun getModule(name: String, reactContext: ReactApplicationContext): NativeModule? =
        if (name == NativeWebfonSpec.NAME) WebfonModule(reactContext) else null

    override fun getReactModuleInfoProvider() = ReactModuleInfoProvider {
        mapOf(NativeWebfonSpec.NAME to ReactModuleInfo(NativeWebfonSpec.NAME, NativeWebfonSpec.NAME, false, false, false, true))
    }
}
