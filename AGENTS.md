# Webfon mobile SDKs

Webfon's SDKs for iOS and Android apps, one repository, public (MIT): this is their source, not a copy. React Native joins them as `react-native/`.

| Path | Contents |
|---|---|
| `Package.swift`, `ios/` | the Swift package `Webfon` and its sample app |
| `android/` | the Kotlin library `io.webfon:sdk` and its sample app |
| `README.md` | the app developer's setup |
| `.github/workflows/release.yml` | the release of both |
| branch `maven` | the Android library's Maven repository, as GitHub Pages serves it |

**Everything here is public the moment it is pushed**, commit messages and unfinished work included: no secret, customer name or private address.

- **Both SDKs behave alike**: a change to one is a change to the other, in the same commit.
- **The other side** (the web page the SDKs open and its messages, the API, the socket) is in Webfon's private repository, webfon-app: its client's `AGENTS.md`, Mobile SDK page, and the decisions in `docs/analysis/mobile-sdk.md`. Apps update late, so a change there must keep every published version working.
- **A change to the public API or to what an app sets up** changes `README.md` here and docs.webfon.io's `integrations/ios` and `integrations/android` (webfon-app, `frontend/docs`).

## Release

`main` holds the source and publishes nothing by itself. Both SDKs have one version, `MAJOR.MINOR.PATCH`: PATCH a fix, MINOR something new, MAJOR when apps must change their code. The tag `X.Y.Z` (no `v`) is the version; no file holds it but `README.md`, in the Android setup.

1. Run both SDKs' tests (below), and name the new version in `README.md` (`io.webfon:sdk:X.Y.Z`). Push to `main`.
2. **Actions › Release › Run workflow**, on `main`, with the same version.
3. Check the run, then the version in `https://webfon.github.io/webfon-mobile-sdk/io/webfon/sdk/maven-metadata.xml`.
4. Name the version in docs.webfon.io's Android setup (webfon-app, `frontend/docs/.vitepress/theme/android/build.gradle.kts`).

The run stops before publishing when the version is out already, when `README.md` names another, or when a test of either SDK fails. Then one push (`--atomic`) adds the Android package to the `maven` branch and tags the commit, which Swift Package Manager reads, and GitHub Pages serves the branch. A failed run is started again with **Re-run failed jobs**.

- **The repository is never renamed, moved or made private, and `maven` only grows**: apps hold both addresses and their version. GitHub redirects a renamed repository's address, but not its Pages address.
- A published version never changes: a bad release is fixed forward with a higher one.
- Swift Package Manager clones the `maven` branch too, some 220 KB a version.
- Not Maven Central: paid for an SDK of a commercial service since 2026-10-01. Not GitHub Packages: it asks a token even for a public package.
- `maven`'s `index.html` sends a browser that opens the Maven address to this repository.
- Settings the release needs: **Pages › Source** GitHub Actions; the `github-pages` environment takes deployments from `main` alone.

## iOS (`ios/`)

The Swift package `Webfon` (iOS 15+, system frameworks alone): `Package.swift` (the repository's root, where Swift Package Manager looks for it) · `Sources/Webfon/` (`Webfon.swift`: the public API, the tokens, the config, Engage, the widget's opening and closing · `Socket.swift`: the native socket · `Identity.swift`: the DPoP key, its JWK, jkt, uid and proofs, the Keychain · `WidgetViewController.swift`: the web view, the bridge, social login · `Launcher.swift`: the native launcher, its icon drawn in code · `PrivacyInfo.xcprivacy`) · `Tests/WebfonTests/` · `Example/` (a SwiftUI app on webfon.dev's Webfon Demo provider, `INFOPLIST_KEY_` usage descriptions; its project names no signing team, so pick yours in Xcode for a phone and leave it out of the commit).

- Public API (static, main actor): `Webfon.start(providerId:getToken:)` (`getToken: ((_ jkt: String) async throws -> String?)?`; every `start` runs it again, `nil` is a visitor, a throw keeps the token held), `setScreen(title:url:)`, `open()`, `logout()`, `onEvent(_:)` (one handler, `(name, payload)`), and `domain` (`webfon.io`: the page at `assets.<domain>/app`, the API at `api.<domain>`; `webfon.dev` for the test environment).
- Identity: a P-256 key in the Secure Enclave (CryptoKit, its blob in the Keychain), a Keychain software key where there is none (the simulator); JWK, jkt (RFC 7638) and uid as dpop.js derives them; CryptoKit signs raw r||s, JWS's form. The member token is one: a sign-in made in the widget (`auth`, or the social login's exchange; the Keychain, `WhenUnlockedThisDeviceOnly`, per provider) before `getToken`'s (memory; a custom login's renewed as `renewIfDue`, on the socket's pings and on the widget's `token`). Socket tokens as `fetchToken`: a custom login's as it is, an identity token through `/member/token` (a 401 drops it), else the visitor's; minted ones kept in memory.
- Native socket while the config's `features.engage` is on and the app is in front alone (closed on `didEnterBackground`; on `didBecomeActive` the config is read again and it opens: at launch a scene-based app reads as in the background until then): `?token=&dpop=&app=ios`, pong, closed after 60 s of silence, 3–30 s backoff jittered to 50–100 %, a new connection when the member changes. `visit` on its `auth:success` and on every `setScreen` (no `browser_name`, `visible` always; `page_load` once per screen and per return to the front, `page_ago` from then); the last call and chat as engage.js keeps them, from its `incoming_call`, `call_ended` and `new_message` (UserDefaults `webfon.contact.<pid>`), with every visit and as `last_contact`.
- Widget: `/app?pid=` (`app.html`; Pages redirects the `.html` address, a round trip more) in a WKWebView over the whole screen, an iPad's too (the widget's `cd-app`), no swipe to dismiss, to the screen's top and bottom edges (the widget pads its own safe-area insets; the sides keep theirs). A spinner and a native close button until `ready` (again after a reload or a killed web process), as a page that never loads would trap the visitor.
- Glass: the page and its web view are see-through, over a `UIVisualEffectView` of the live app (`.overFullScreen`), never a picture of it; it comes once the widget is in place (`frost`, after `zoom`), as an app frosted with nothing over it reads as frozen; a widget not open 0.4 s after the tap shows the wait on it (`showLoading`: spinner and close button); the glass and the status bar's style take the theme of the page's `theme-color`, the widget's panel color. The app's screens are not told they are covered (no `viewWillDisappear`, no `onDisappear`, as under Apple's own sheets): `open` and `close` tell the app, so `close` goes to its handler whatever closed the widget.
- Keyboard: the web view ends above it, by its notification (`keyboardLayoutGuide` ends at the safe area before iOS 17), which also tells the page (`keyboard`): the widget's footer goes while it is up. No form bar over it (`inputAccessoryView`). The page's scroll stays at zero unless zoomed in: WebKit slides the page to the field while the view shrinks for it, and the page would drop and come back up.
- Closing: opened for a call (the ring card's answer), it closes with it: on the widget's `call_ended` event, or on the native socket's `call_ended` before the answer went through (but `answered_elsewhere`, and `rejected`: the widget's own no, the microphone's, which it explains); one the visitor opened stays. An open widget is asked to close itself (`close`), which is the visitor's X too. Its `close` event closes it, shrinking the web view into the middle of its launcher (`zoom`, by the layer above it: a view's own transform would move its safe area, and the page with it). Through the presenter (`close()`): the widget's own dismiss would close only what it has open, a file picker, and leave the visitor in it.
- Minimized (`minimize()`): on a `close` while the page's `state` says a call or a chat is live, the page runs on in the app's window at 1×1 and `Launcher.swift` draws the widget's launcher over it: over the widget's own X first, turning into the chat icon, then above the app's tab bar (below its navigation bar in a top corner), counting the `message` events, or where the visitor dragged it. A tap, `open()` or an answered ring opens it again; both over, it closes. 1×1 and nothing else: WebKit stops the camera of a web view that is hidden, see-through, clipped or off the screen, and the microphone of one in no window (measured on iOS 18.6 and 26.5). The launcher's window is the button's size: a full-screen one would take the status bar over, and iOS misplaces a small one on a turn, so it is placed again. An agent's call rings on the ring card off the page's `state`, declined through the page (`decline`), as the native socket runs for Engage alone; the card goes in the background and is back with the app for what is left of the call's 30 s (fixed by the socket: a page that slept with the app still tells one that is over).
- Ring card (`RingCard.swift`): an `incoming_call` with the widget closed rings natively, the widget's card in its layout: the agent, decline (`reject_call` on the native socket) and answer (the widget opens on the call screen with the frame as `init`'s `ring` and answers it). Its own window, over the app's modals and above the keyboard, never key (a touch would make it so, and the widget would open in it and go with the card), touches beside the card passed on. The ring (`ring.wav`, the widget's double ring) is a system alert sound: a silenced phone vibrates, the app's audio session is untouched. It goes on that call's `call_ended`, 2 s past `ring_timeout`, in the background, on an identity change and when the widget opens (which then rings itself). Its texts are the widget's (`RingTexts`, copied from its locales). With the widget open the call rings in it.
- Page kept ready (Engage alone: `prepare()` on the socket's `auth:success` and after the widget closes): the next widget's web view, loaded and waiting at `init` (unanswered until `start()`), so the widget opens in ~0.1 s instead of 0.6–1.9 s (simulator). It waits in the key window, hidden: outside a window iOS runs the page at background priority and it stalls for the whole opening animation. Dropped in the background, on a memory warning, when its load fails or its process dies, and when Engage is off; the widget then loads its own page.
- Bridge: messages from the assets origin's main frame alone. `init` (`webviewMediaUpload`: both usage descriptions in the app's Info.plist; `webviewScreenShare`: its `screen-capture` background mode), `sign`, `token`, `ready`, `auth` (a token equal to the held one, or a second null, changes nothing), `oauth` (the API's host alone: `return=app&challenge=` added, `ASWebAuthenticationSession` on `webfon-<pid>`, the code and verifier to `oauth/exchange`, then a reload; a cancel or an error changes nothing), `link` (`UIApplication.open`), `event` (the app's handler first). The microphone and camera are granted to the assets origin.

### Test

```sh
xcodebuild test -scheme Webfon -destination 'platform=iOS Simulator,name=iPhone 16'
xcodebuild -project ios/Example/WebfonExample.xcodeproj -scheme WebfonExample -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

The tests: jkt and uid of a fixed JWK against what dpop.js computes for it, the proof's header, payload and raw signature, the socket URL, the backoff's bounds, JWT claims. The sample app runs in Xcode on a simulator (Open, two screens calling `setScreen`, Sign out); the native socket needs its provider's Engage on. Calls need a device: the simulator has no camera, and its microphone is the Mac's.

## Android (`android/`)

The iOS SDK in Kotlin: the same behaviour, written from `ios/Sources/`, so a change to one is a change to both. What follows is what Android does its own way; the rest is [iOS](#ios-ios)'s section. Supported from Android 10, Chromium's own floor since 139. `minSdk` stays 24, React Native 0.88's and Capacitor 8's: a higher one stops the build of every tenant's app below it. On Android 7 to 9 the SDK promises only not to crash the app.

`webfon/`, the library `io.webfon.sdk`: `Webfon.kt` (the public API, the tokens, the config, Engage, the widget's opening and closing) · `Socket.kt` · `Identity.kt` (the DPoP key, its JWK, jkt, uid and proofs; `Vault`, a member's sign-in) · `Widget.kt` (the web view, its window, the bridge, social login) · `Launcher.kt` (the native launcher, its drawings) · `RingCard.kt` · `Overlay.kt` (their small window) · `Screens.kt` (the app's screens) · `HelperActivity.kt` (permissions, the file picker, the login's tab) · `CallService.kt` (the microphone in the background) · `Files.kt` (the camera's files, the SDK's start) · `example/` (plain views, on webfon.dev's Webfon Demo provider). Dependencies: OkHttp, `androidx.webkit`, `androidx.core`, `kotlinx-coroutines-android`; the Maven package brings them. Kotlin's `languageVersion` stays behind, as an app's compiler reads a library one version ahead at most.

Kept small: no feature, setting or old-version path beyond iOS's behaviour and what Android forces.

- Public API: `object Webfon`: `start(providerId, getToken)` (`(suspend (jkt: String) -> String?)?`, called on the main thread), `setScreen(title, url)` (the same screen again is no new one: an activity's `onResume` runs after every dialog of the system's), `open()`, `logout()`, `onEvent { name, payload: JSONObject? -> }`, `domain`. Any thread may call it: it all runs in `scope`, on the main one. No `Context` asked: Android starts `Files` (a FileProvider) before the app's first screen, and the SDK follows the screens from there.
- Identity: a P-256 key in the Keystore; where a phone's Keystore fails, one for that run alone. The member's sign-in (`Vault`): AES-GCM under another Keystore key, in `noBackupFilesDir`.
- Windows, not an activity: the widget is a `Dialog` on the app's activity in front, so the app's screens stay live under it as on iOS. `Screens` follows the activities; its `Guest`s (the widget, the launcher, the ring card) move to the next one, and off one that goes (a turn of the phone remakes it). The web view's context (`MutableContextWrapper`) moves with them; it never reloads. `HelperActivity` is never a host.
- `Overlay` (the launcher, the ring card): a window as large as its view, without focus, touches beside it the app's; placed from the host's size, bars and keyboard at each of its frames, as no listener of the app's is taken over. Its `LayoutParams.token` is the first screen's until cleared: else it is added to that one again. Such a window lies over the keyboard, so the launcher and the card keep above it. A dialog the app opens later lies over them.
- Minimized: the web view sits in the launcher's window, one CSS pixel large behind the icon: the page stays `visible`, without focus. Measured on Android 17 and 10: the microphone and the camera go on there, across the app's activities and turns. The launcher rests 88 dp off the edge, always: no view says where a Compose, React Native or Flutter bar is. While the widget shrinks or grows, its window draws the icon itself; the two change places when both are drawn. `offscreenPreRaster`: Chromium else draws only what shows of a web view scaled to a speck.
- Glass: the window's own background blur (Android 12) under one tint, which is all there is without the blur (older, or switched off). Theme: the page's `theme` message, as a web view does not tell its page's `theme-color`. Edges: `env(safe-area-inset-*)` works from WebView 136 on; an older one stays between the bars (`tellsInsets`: Android 7 has none newer). The phone's font size reaches the page, 120 % at most: the widget's layout breaks beyond.
- Back is the widget's close button (`close`), or closes a widget that is not there yet.
- A web view that is missing, being updated or older than the bridge (`WEB_MESSAGE_LISTENER`) throws as it is made: nothing opens, a line in the log.
- `HelperActivity`: Android answers an activity alone. See-through, one errand at a time, gone with the answer. Exported for the login's `webfon-<pid>` address (the app's `manifestPlaceholders["webfonScheme"]`; without it the app does not build), so it trusts no intent: it runs the errand the SDK waits for, and closes without one. A permission; the file picker (any file, as a filter hides `.md` and `.mov`; a photo or a video through `Files` once the camera is allowed); the browser tab, an intent with a custom tab's one extra, so no `androidx.browser`. A picked file is readable to the activity that asked until it closes: `Files.Pick` passes the permission to the app, as the widget reads the file on Send.
- `CallService`: from the page's `call` (with its permission prompt and queue), not from `call_answered`: Android starts no microphone service from the background, and a visitor may wait in another app. Only where the app declares `FOREGROUND_SERVICE_MICROPHONE`, as iOS's Audio mode is the app's own: Google Play asks the app's maker to show what it is for. The camera ends in the background, and does not come back by itself. Swiped away, the app's call ends.
- A minimized widget's ring card is back with the app as on iOS, also for an agent's call its page heard of in the background. A link the app itself opens closes the widget, which would lie over that screen.
- `webviewMediaUpload` is always true, `webviewScreenShare` never: a web view has no `getDisplayMedia`.
- R8 needs no rule. `uses-feature`: the camera and the microphone are optional, else Google Play hides the app from devices without them.

### Test

```sh
cd android
./gradlew :webfon:testDebugUnitTest :webfon:lintRelease   # with ANDROID_HOME, or sdk.dir in local.properties
./gradlew :example:installDebug
```

The tests are the iOS SDK's (jkt and uid against dpop.js, the proof, the socket URL, the backoff, JWT claims, the ring card's texts) and Java's DER signature as raw r||s. An emulator can try all but the sound's way out: it has a camera and a silent microphone. Its WebView is the image's: the widget wants Chromium 100.
