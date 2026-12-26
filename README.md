# Kemudi

Android Auto on a CarbitLink head unit, over a USB cable. The phone runs Android Auto and Kemudi sends the picture to the car screen.

Tried on a Proton Saga MC2. Other head units are untested.

## Needs

- Android 10 or newer, with Android Auto installed
- Android Auto developer mode, with **Start head unit server** turned on
- The car's Bluetooth paired, for sound

## Build

With the Android SDK installed:

```
cd app
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/app/build/outputs/apk/debug/`.

## Notes

- `assets/aa/` holds the Android Auto head unit certificate and key published by the aasdk project. They do not belong to Kemudi, and Google can block them at any time.
- Kemudi is not made or endorsed by Google, Carbit or any car maker.
- No licence has been chosen yet, so all rights are reserved.
