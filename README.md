# KDE Connect - Android app (personal fork)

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

## Original README

Everything above is about this fork only. KDE Connect itself (what it is, features, how to install
the official app, contributing, license) is described in the unchanged upstream README:

- [README.md on the `master` branch](../../blob/master/README.md) of this repository
  (upstream as of the fork point);
- [README.md on invent.kde.org](https://invent.kde.org/network/kdeconnect-android/-/blob/master/README.md)
  (current upstream).

License: unchanged, [GNU GPL v2](https://www.gnu.org/licenses/gpl-2.0.html) and
[GNU GPL v3](https://www.gnu.org/licenses/gpl-3.0.html), as upstream.
