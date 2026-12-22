# Ionlink

An unofficial Android app for the **Hyundai Ioniq 5** on **Bluelink Canada**. It shows the car as one big
rendered picture that changes with the car's state: doors, hood, tailgate, charge port, lights, climate and
charging.

- Lock and unlock, remote climate, horn and lights, start and stop charging
- Battery, range, charge limits and the off-peak charge schedule
- Recent trips' energy use, service schedule and the monthly health report
- The car's location on a map
- A home-screen widget, and app-icon shortcuts (lock, map, refresh)
- Notifications from a light background check every 30 minutes
- Fingerprint lock on opening the app

Your Bluelink sign-in stays on your phone: the password and PIN are encrypted with an Android Keystore key,
and the app talks only to Hyundai's Bluelink servers and, to look for new versions, GitHub.

> Not affiliated with or endorsed by Hyundai. Bluelink is Hyundai's trademark. It uses the same calls as the
> official app, which can change without notice. Use it at your own risk.

## Install

1. On your Android phone (Android 12 or newer), open the
   [latest release](https://github.com/CommodoreCanadia64/Ionlink/releases/latest) and download
   `Ionlink-<version>.apk`.
2. Open the file. Android asks you to allow installing apps from your browser or file manager: allow it.
   Play Protect may warn that it doesn't know the app; choose to install anyway.
3. Open Ionlink and sign in with your **Bluelink Canada** account and PIN. Bluelink sends a code by email or
   text the first time.

Ionlink works only with Bluelink **Canada** accounts, and it was made for the Ioniq 5. Other Hyundai EVs on
Bluelink Canada may work, but the picture is always an Ioniq 5.

From 1.4 on, Ionlink checks here for new releases: an **⬆ Update** button shows in the app and a notification
arrives when there's a new version. Tap it, allow Ionlink to install apps the first time, and confirm. Your
sign-in is kept. (From 1.3, install the newer APK over the old one by hand.)

## Building

Android SDK 35, JDK 17:

```
./gradlew assembleDebug
```

The APK is in `app/build/outputs/apk/debug/`. Android 12 (API 31) or newer.

`tools/` holds the scripts used to make the icon and to check where each car part sits on the picture.

## License

The code is MIT (see `LICENSE`).

The car pictures (`app/src/main/assets/`) and app icons are renders of a 3D model and are **not** MIT:

This work is based on "2024 Hyundai Ioniq 5 N"
(https://sketchfab.com/3d-models/2024-hyundai-ioniq-5-n-8d16325eb7974a948627b3cd77f30f52) by Ddiaz Design
(https://sketchfab.com/ddiaz-design) licensed under CC-BY-NC-4.0
(http://creativecommons.org/licenses/by-nc/4.0/)
