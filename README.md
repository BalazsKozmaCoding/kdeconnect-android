# KDE Connect - Android app

> **Personal fork.** This `personal` branch is upstream KDE Connect plus the two Remote input
> features below, and this note. The features themselves live on the clean
> [`gyro-hold`](../../tree/gyro-hold) branch (no README changes), ready for a possible upstream
> merge request. `master` is the untouched upstream state the work is based on.

## Added in this fork

Both features are in **Remote input → ⚙ Remote input settings**, off by default, and change nothing
until switched on.

<table>
<tr>
<td width="50%"><img src="docs/personal/remote-input-hold-button.png" alt="Remote input with the Hold to move with gyroscope button above the mouse buttons"></td>
<td width="50%"><img src="docs/personal/remote-input-settings.png" alt="Remote input settings with Pinch to zoom, Enable gyroscope mouse and Hold a button to use the gyroscope switched on"></td>
</tr>
<tr>
<td align="center"><sub>The hold button in Remote input</sub></td>
<td align="center"><sub>The new settings</sub></td>
</tr>
</table>

### Hold a button to use the gyroscope

<img src="docs/personal/gyro-hold.svg" alt="Holding the button and turning the phone moves the pointer; with the button released only touch moves it" width="480">

The stock gyroscope mouse is either always on or off, so the pointer drifts whenever the phone
moves. With **Enable gyroscope mouse** and **Hold a button to use the gyroscope** both on, Remote
input shows a wide **Hold to move with gyroscope** button above the mouse buttons:

- while the button is held, turning the phone moves the pointer (aim, then release);
- when it is released, gyroscope input is ignored and the screen is a normal touchpad again
  (move, tap to click, two fingers to scroll).

Code: `MousePadActivity.kt` (`onSensorChanged` returns early unless the button is held;
`setupGyroHoldButton()` tracks the press), `activity_mousepad.xml`, `mousepadplugin_preferences.xml`.

### Pinch to zoom

<img src="docs/personal/pinch-to-zoom.svg" alt="Spreading two fingers sends Meta+= and the desktop zooms in; pinching sends Meta+- and it zooms out" width="480">

With **Pinch to zoom** on, a two-finger gesture on the touchpad is either a scroll or a pinch,
decided by what changes first: if the fingers move together it scrolls as before; if the distance
between them changes clearly faster, it is a pinch. Every 25 % change of the finger distance sends
one zoom step to the desktop. A quick pinch no longer counts as a two-finger tap (right click).

The KDE Connect protocol has no zoom message, so the app sends the desktop's zoom shortcuts through
the existing key-with-modifier fields: **Meta+=** (KWin *Zoom In*) and **Meta+-** (*Zoom Out*).
This needs the KDE Plasma Zoom desktop effect with its default shortcuts; other desktops need the
same shortcuts bound to their zoom.

Code: `MousePadActivity.kt` (`trackPinch()`, scroll gated in `onScroll`), `MousePadPlugin.kt`
(`sendZoom()`).

### Build and install next to the Play Store app

The debug build already uses the application id `org.kde.kdeconnect_tp.debug`, so it installs
alongside the official app and pairs with the computer as a separate device.

```bash
./gradlew assembleDebug
adb install -r build/outputs/apk/debug/kdeconnect-android-debug.apk
```

Needs JDK 17+ (tested with 21), Android SDK platform `android-37.0` and build-tools `36.0.0`.

---

KDE Connect is a multi-platform app that allows your devices to communicate (eg: your phone and your computer).

## (Some) Features
- **Shared clipboard**: copy and paste between your phone and your computer (or any other device).
- **Notification sync**: Read and reply to your Android notifications from the desktop.
- **Share files and URLs** instantly from one device to another.
- **Multimedia remote control**: Use your phone as a remote for Linux media players.
- **Virtual touchpad**: Use your phone screen as your computer's touchpad and keyboard.

All this without wires, over the already existing Wi-Fi network, and using TLS encryption.

## About this app

This is a native Android port of the KDE Connect Qt app. You will find a more complete readme about KDE Connect [here](https://invent.kde.org/network/kdeconnect-kde/).

## How to install this app

You can install this app from the [Play Store](https://play.google.com/store/apps/details?id=org.kde.kdeconnect_tp) as well as [F-Droid](https://f-droid.org/repository/browse/?fdid=org.kde.kdeconnect_tp). Note you will also need to install the [desktop app](https://invent.kde.org/network/kdeconnect-kde) for it to work.

## Contributing

A lot of useful information, including how to get started working on KDE Connect and how to connect with the current developers, is on our [KDE Community Wiki page](https://community.kde.org/KDEConnect)

For bug reporting, please use [KDE's Bugzilla](https://bugs.kde.org). Please do not use the issue tracker in GitLab since we want to keep everything in one place.

To contribute patches, use [KDE Connect's Gitlab](https://invent.kde.org/network/kdeconnect-android/).
On Gitlab (as well as on our [old Phabricator](https://phabricator.kde.org/tag/kde_connect/)) you can find a task list with stuff to do and links to other relevant resources.
It is a good idea to also subscribe to the [KDE Connect mailing list](https://mail.kde.org/mailman/listinfo/kdeconnect).

Please know that all translations for all KDE apps are handled by the [localization team](https://l10n.kde.org/). If you would like to submit a translation, that should be done by working with the proper team for that language.

## License
[GNU GPL v2](https://www.gnu.org/licenses/gpl-2.0.html) and [GNU GPL v3](https://www.gnu.org/licenses/gpl-3.0.html)

If you are reading this from GitHub, you should know that this is just a mirror of the [KDE Project repo](https://invent.kde.org/network/kdeconnect-android/).
