# Webfon mobile SDKs

Webfon's live chat and calls in your app: the widget opens in a web view over your screens, and an agent can call
a visitor who is using the app. [iOS](#ios), [Android](#android) and [React Native](react-native/README.md).

Issues and pull requests are closed here. How the SDKs are built, tested and released: [AGENTS.md](AGENTS.md).

## iOS

iOS 15 or later, Swift Package Manager, no dependencies.

1. In Xcode, **File › Add Package Dependencies…**, enter `https://github.com/webfon/webfon-mobile-sdk` and add the
   `Webfon` library to your app target.
2. In your app's Info.plist, add `NSMicrophoneUsageDescription` and `NSCameraUsageDescription` (calls, and photos
   and videos in the chat). Without both, the chat offers documents alone. Add two `UIBackgroundModes` too: `audio`
   keeps a call's sound on while the visitor is in another app, `screen-capture` lets them share their screen in a
   call, on iOS 27 and later.
3. Start it once, at launch, with your widget's ID from the Webfon panel:

```swift
import Webfon

Webfon.start(providerId: "YOUR-PROVIDER-ID")
```

Then:

```swift
Webfon.open()                                    // a "Talk to us" button
Webfon.setScreen(title: "Checkout", url: URL(string: "https://example.com/checkout"))   // each screen, for Engage
Webfon.onEvent { name, payload in }              // open, close, login, logout, conversation_started, call_answered, call_ended, message
Webfon.logout()                                  // your user signed out
```

Your screen stays active behind the widget, and nothing tells it that it is covered: if it plays video or sound, pause
it on `open` and resume it on `close`.

Closed during a call or a chat, the widget goes on behind its launcher, which stays over your app until both end and
opens it again: `close` and `open` come then too. A chat still open when your app is started again comes back there by
itself, with the messages that came meanwhile counted on it.

### Signed-in users

Give `start` a `getToken`: your backend signs a token for the user with the provider's secret key, its `cnf.jkt`
the value passed in, as in Webfon's custom login for the web
([Authentication](https://docs.webfon.io/guide/authentication)). Return `nil` for a visitor; throw when your backend
cannot be reached, and the token held stays. Call `start` again after the user signs in or out.

```swift
Webfon.start(providerId: "YOUR-PROVIDER-ID") { jkt in
    try await MyBackend.webfonToken(jkt: jkt)
}
```

### Engage and calls

With Engage on for the provider, the app keeps a connection to Webfon while it is in the foreground: the visitor
shows in your agents' Engage list with the screen given to `setScreen`, and an agent's call rings in a card at the
bottom of your app; answering it opens the widget on the call. The connection closes in the background: calls reach the app while it is open.

## Android

Android 10 or later, Kotlin. Your app's `minSdk` can be 24 or higher: on Android 7 to 9 the widget may not open, and your
app runs on.

1. Add Webfon's repository and the library. `latest.release` is its newest version, and a later one comes with your next
   builds; to stay on one version, write its [number](https://github.com/webfon/webfon-mobile-sdk/tags) instead.
   `webfonScheme` is where a social login comes back to:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        maven("https://webfon.github.io/webfon-mobile-sdk")
    }
}

// app/build.gradle.kts
android {
    defaultConfig {
        manifestPlaceholders["webfonScheme"] = "webfon-YOUR-PROVIDER-ID"
    }
}

dependencies {
    implementation("io.webfon:sdk:latest.release")
}
```

2. Optional: to keep a call's microphone on while the visitor is in another app, add this to your `AndroidManifest.xml`.
   Google Play then asks you what it is for (Play Console, **App content › Foreground service permissions**). The
   microphone and camera permissions come with the library.

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE"/>
```

3. Start it once, in your `Application`'s `onCreate`, with your widget's ID from the Webfon panel:

```kotlin
import io.webfon.sdk.Webfon

Webfon.start("YOUR-PROVIDER-ID")
```

Then, as on iOS:

```kotlin
Webfon.open()                                    // a "Talk to us" button
Webfon.setScreen("Checkout", "https://example.com/checkout")   // each screen, for Engage: in onResume, or a LaunchedEffect
Webfon.onEvent { name, payload -> }              // open, close, login, logout, conversation_started, call_answered, call_ended, message
Webfon.logout()                                  // your user signed out

// Signed-in users: null for a visitor, a throw keeps the token held
Webfon.start("YOUR-PROVIDER-ID") { jkt -> MyBackend.webfonToken(jkt) }
```

What the iOS part says of signed-in users, Engage, calls and the launcher holds here too. Android phones cannot share their
screen in a call.

To build the library yourself: `android/`, `./gradlew :webfon:assembleRelease`.

## License

MIT
