# Webfon for React Native

[Webfon](https://webfon.io)'s live chat and calls in your app: the widget opens over your screens, and an agent can call a
visitor who is using the app. iOS and Android, with Expo or without. A step-by-step setup with your own values filled in:
[docs.webfon.io](https://docs.webfon.io/integrations/react-native).

React Native 0.85 or later (Expo SDK 56 or later). Webfon supports iOS 15.1 and Android 10, and later. The package holds native
code: it runs in your own build, not in Expo Go.

## Set up with Expo

```sh
npx expo install @webfon/react-native
```

Add the plugin to your `app.json`, with your widget's ID from the Webfon panel. The two texts are what iOS shows when it asks the
visitor for their microphone and camera: without yours, the plugin writes these.

```json
{
  "expo": {
    "plugins": [["@webfon/react-native", { "providerId": "YOUR-PROVIDER-ID" }]],
    "ios": {
      "infoPlist": {
        "NSMicrophoneUsageDescription": "Lets you talk to our team on a call.",
        "NSCameraUsageDescription": "Lets you show your camera on a video call and send photos and videos in the chat.",
        "UIBackgroundModes": ["audio", "screen-capture"]
      }
    }
  }
}
```

Then build your app again: `npx expo run:ios`, `npx expo run:android` or EAS Build.

## Set up without Expo

```sh
npm install @webfon/react-native
```

1. With CocoaPods, run `pod install` in `ios/`. Swift Package Manager, React Native 0.89's own, needs nothing.
2. Add your widget's ID from the Webfon panel to `android/gradle.properties`, on a line of its own. A social login comes back to
   your app by it; without it the Android app does not build.

```properties
webfonProviderId=YOUR-PROVIDER-ID
```

3. In your iOS app's Info.plist, add `NSMicrophoneUsageDescription` and `NSCameraUsageDescription` (calls, and photos and videos
   in the chat). Without both, the chat offers documents alone.

## Calls in the background

- **iOS:** two `UIBackgroundModes`. `audio` keeps a call's sound on while the visitor is in another app, `screen-capture` lets them
  share their screen in a call, on iOS 27 and later.
- **Android, optional:** to keep a call's microphone on while the visitor is in another app, add the permission
  `android.permission.FOREGROUND_SERVICE_MICROPHONE` (with Expo, in `android.permissions`). Google Play then asks you what it is for
  (Play Console, **App content › Foreground service permissions**).

## Use

Start it once, outside your components: in Expo Router's `app/_layout.tsx`, or in `App.tsx` or `index.js`.

```tsx
import { Webfon } from '@webfon/react-native';

Webfon.start('YOUR-PROVIDER-ID');
```

Then:

```tsx
<Button title="Talk to us" onPress={Webfon.open} />

Webfon.setScreen('Checkout', 'https://example.com/checkout');   // each screen, for Engage
Webfon.onEvent((name, payload) => {});                          // open, close, login, logout, conversation_started, call_answered, call_ended, message
Webfon.logout();                                                // your user signed out
```

Your navigation tells Engage the screens:

```tsx
// Expo Router, in app/_layout.tsx
const path = usePathname();
useEffect(() => Webfon.setScreen(path, `https://example.com${path}`), [path]);

// React Navigation, around your NavigationContainer
const navigation = useNavigationContainerRef<any>();
const report = () => Webfon.setScreen(navigation.getCurrentRoute()!.name);

<NavigationContainer ref={navigation} onReady={report} onStateChange={report}>
```

### Signed-in users

Give `start` your `getToken`: your backend signs a token for the user with the provider's secret key, its `cnf.jkt` the value passed
in, as in Webfon's custom login for the web ([Authentication](https://docs.webfon.io/guide/authentication)). Return `null` for a
visitor; throw when your backend cannot be reached, and the member stays signed in. Call `start` again after the user signs in or
out.

```tsx
Webfon.start('YOUR-PROVIDER-ID', (jkt) => myBackend.webfonToken(jkt));
```

### Good to know

- Your screens stay active behind the widget, and nothing tells them that they are covered: if one plays video or sound, pause it on
  `open` and resume it on `close`.
- Closed during a call or a chat, the widget goes on behind its launcher, which stays over your app until both end and opens it
  again: `close` and `open` come then too. On Android, a `Modal` you open meanwhile covers the launcher until it closes.
- An agent's call reaches the app while it is open in the foreground.
- Android phones cannot share their screen in a call.

The package is Webfon's iOS and Android SDKs with a thin layer of JavaScript. Their source, and this package's:
[webfon/webfon-mobile-sdk](https://github.com/webfon/webfon-mobile-sdk).

## License

MIT
