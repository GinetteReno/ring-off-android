# Ring Off for Android

A Ring doorbell on your Android phone, minus the subscription.

The Android sibling of [Ring Off for iPhone](https://github.com/GinetteReno/ring-off-iphone): an unofficial app for [Ring Off](https://github.com/m4rcelnoel/ring-off), the server that runs your doorbell from a box at home.

- Live video with sound
- Talk to whoever's at the door
- Alerts that open the camera when you tap them
- Clips: watch, swipe to delete, hold to save to your phone
- Battery and Wi-Fi, with an honest "updated 2 hrs ago"

No Google services, no accounts, no tracking. It talks to your server and nothing else.

## Fair warning

This is 0.1. It has only ever run in an emulator, against a pretend doorbell. If it misbehaves on a real phone, that's news. Please open an issue.

## Install

Grab the APK from [Releases](../../releases) and open it. Android will ask whether you trust it. Then type your Ring Off address and sign in.

## Alerts

There's no Google push in here, so the app keeps a quiet connection open to the [push relay](https://github.com/GinetteReno/ring-off-iphone/tree/main/relay) and shows alerts as they arrive. The price: a little battery (more on mobile data), a small permanent notification, and an alert that fires while your phone is offline is gone for good. Android may also nap the connection unless you let the app skip battery optimisation. It asks.

The relay still wants an Apple push key to start, even if nobody in the house owns an iPhone. That's on the list.

Talk needs the [intercom patch](https://github.com/GinetteReno/ring-off-iphone/tree/main/intercom). Sound in clips needs the [recorder patch](https://github.com/GinetteReno/ring-off-iphone/tree/main/recorder) until Ring Off ships its own fix.

## Build

JDK 17 and the Android SDK, then:

    ./gradlew assembleDebug

Not affiliated with Ring, Amazon, or the Ring Off project. Ring is Amazon's trademark. MIT.
