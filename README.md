# Ring Off for Android

A Ring doorbell on your Android phone, minus the subscription.

The Android sibling of [Ring Off for iPhone](https://github.com/GinetteReno/ring-off-iphone): an unofficial app for [Ring Off](https://github.com/m4rcelnoel/ring-off), the server that runs your doorbell from a box at home.

- Live video with sound
- Talk to whoever's at the door
- Alerts that open the camera when you tap them
- Clips: watch, swipe to delete, hold to save to your phone
- Battery and Wi-Fi, with an honest "updated 2 hrs ago"

No accounts, no tracking. It talks to your server and nothing else, unless whoever runs the server switches on Google push (see Alerts).

## Fair warning

This is 0.1. It has only ever run in an emulator, against a pretend doorbell. If it misbehaves on a real phone, that's news. Please open an issue.

## Install

You'll need:

- A [Ring Off](https://github.com/m4rcelnoel/ring-off) server that already shows your doorbell in a browser. Their [install guide](https://m4rcelnoel.github.io/ring-off/docs/guide/installation) gets you there.
- A phone on Android 8 or newer that can reach that server: same Wi-Fi, a VPN, or an https address. Plain http only works on your home network.

Then:

1. On the phone, open [Releases](../../releases) and download the `.apk` under Assets.
2. Open it. Android will ask whether your browser may install apps. Say yes, then Install.
3. Type the address you use for Ring Off and sign in.

Video, clips and battery work straight away. Three extras live on the server:

- Alerts need the [push relay](https://github.com/GinetteReno/ring-off-iphone/tree/main/relay)
- Talk needs the [intercom patch](https://github.com/GinetteReno/ring-off-iphone/tree/main/intercom)
- Sound in clips needs the [recorder patch](https://github.com/GinetteReno/ring-off-iphone/tree/main/recorder), until Ring Off ships its own fix

## Alerts

Out of the box the app keeps a quiet connection open to the relay and shows alerts as they arrive. The price: a little battery (more on mobile data), a small permanent notification, and an alert that fires while your phone is offline is gone for good. Android may also nap the connection unless you let the app skip battery optimisation. It asks.

Want the ordinary kind of push instead? Whoever runs the server can [switch on Google push](https://github.com/GinetteReno/ring-off-iphone/tree/main/relay#google-push-for-android-optional) with a free Firebase project of their own. Phones notice by themselves. No permanent notification, next to no battery, and an alert waits up to an hour for a phone that's offline.

The catch: in that mode the alert text passes through Google, and your phone needs Google Play services. The app carries Google's messaging library for this. It stays asleep unless your server offers Google push and you have alerts on.

Google push is new and so far unproven. Nobody has run it against a real Firebase project yet.

## Build it yourself

You need [JDK 17](https://adoptium.net/temurin/releases/?version=17) and the Android SDK ([Android Studio](https://developer.android.com/studio) brings one). Then:

    ./gradlew assembleDebug

The APK lands in `app/build/outputs/apk/debug/`.

Not affiliated with Ring, Amazon, or the Ring Off project. Ring is Amazon's trademark. MIT.
