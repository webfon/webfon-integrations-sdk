package io.webfon.example

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import io.webfon.sdk.Webfon

class ExampleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Webfon.domain = "webfon.dev"
        Webfon.start(getString(R.string.provider_id))
        Webfon.onEvent { name, payload -> Log.i("Example", "Webfon event: $name ${payload ?: ""}") }
    }
}

class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title = "Home"
        setContentView(
            column(
                button("Products") { open("Products") },
                button("Orders") { open("Orders") },
                button("Talk to us") { Webfon.open() },
                button("Sign out of Webfon") { Webfon.logout() },
                EditText(this).apply { hint = "A field of the app's" },
            )
        )
    }

    override fun onResume() {
        super.onResume()
        Webfon.setScreen("Home", "https://example.com/")
    }

    private fun open(title: String) = startActivity(Intent(this, ScreenActivity::class.java).putExtra("title", title))
}

class ScreenActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title = intent.getStringExtra("title")
        setContentView(column(button("Talk to us") { Webfon.open() }))
    }

    override fun onResume() {
        super.onResume()
        Webfon.setScreen("$title", "https://example.com/${"$title".lowercase()}")
    }
}

private fun Activity.column(vararg views: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    fitsSystemWindows = true
    views.forEach(::addView)
}

private fun Activity.button(text: String, onTap: () -> Unit) = Button(this).apply {
    this.text = text
    setOnClickListener { onTap() }
}
