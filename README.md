# KDE Connect - Android app (personal fork)

<sub>(**[AI transparency](https://github.com/BalazsKozmaCoding/ai-transparency):** proposed by <img src="docs/personal/transparency/human.svg" alt="human" align="absmiddle"> · drafted by <img src="docs/personal/transparency/ai.svg" alt="AI" align="absmiddle"> · reviewed by <img src="docs/personal/transparency/human.svg" alt="human" align="absmiddle"> · approved by <img src="docs/personal/transparency/human.svg" alt="human" align="absmiddle"> partly (by section))</sub>

This is a personal fork of KDE Connect's Android app. On the **Remote input** screen, which turns
the phone into a touchpad for the computer, it lets you move the pointer by turning the phone while
you hold a button, zoom the desktop with two fingers, and dictate text to the computer.

Branches: `personal` (this one) is the app with the additions and this README.
[`gyro-hold`](../../tree/gyro-hold) has only the additions, without README changes, so they can
be offered to KDE. `master` is KDE's code, unchanged.

## Added in this fork

All in **Remote input**:

- [Hold a button to use the gyroscope](#hold-a-button-to-use-the-gyroscope), with a quick tap to click
  and buttons you can move to where your thumb is;
- [Pinch to zoom](#pinch-to-zoom) the desktop;
- [Dictation](#dictation) with the <img src="docs/personal/icon-mic.svg" height="18" alt="microphone icon" align="center"> button: see the text first, then send it.

The gyroscope and pinch features are switched on in **⚙ Remote input settings** (off by default).

### Hold a button to use the gyroscope

<img src="docs/personal/gyro-hold.svg" alt="Holding the button and turning the phone moves the pointer; with the button released only touch moves it" width="480">

The stock gyroscope mouse is either always on or off, so the pointer drifts whenever the phone
moves. With **Enable gyroscope mouse** and **Hold a button to use the gyroscope** both on, Remote
input shows a wide **Hold to move with gyroscope** button above the mouse buttons:

- while the button is held, turning the phone moves the pointer (aim, then release);
- when it is released, gyroscope input is ignored and the screen is a normal touchpad again
  (move, tap to click, two fingers to scroll);
- a quick tap on the button (under 0.2 s) is a left click, so you can aim and click with one thumb.

**Movable buttons.** The gyroscope button and the mouse buttons form one block with a small grab
handle on top. Drag the handle to move the block up or down to where your thumb reaches it best;
the position is remembered per computer.

Code: `MousePadActivity.kt` (`onSensorChanged` returns early unless the button is held;
`setupGyroHoldButton()` tracks the press and the quick tap; `setupControlsDrag()` moves the block),
`activity_mousepad.xml`, `mousepadplugin_preferences.xml`.

<p align="right"><sub><a href="https://github.com/BalazsKozmaCoding/ai-transparency/tree/section-approval#approving-section-by-section">approved</a> at <a href="https://github.com/BalazsKozmaCoding/kdeconnect-android/compare/1969518...personal"><code>1969518</code></a></sub></p>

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

<p align="right"><sub><a href="https://github.com/BalazsKozmaCoding/ai-transparency/tree/section-approval#approving-section-by-section">approved</a> at <a href="https://github.com/BalazsKozmaCoding/kdeconnect-android/compare/1969518...personal"><code>1969518</code></a></sub></p>

### Dictation

<img src="docs/personal/dictation.svg" alt="Speaking into the phone fills the dictation panel word by word; send pastes the text on the computer where the cursor is" width="520">

The <img src="docs/personal/icon-mic.svg" height="18" alt="microphone icon" align="center"> button in the Remote input toolbar opens a dictation panel and starts listening:

- what you say appears **word by word** in an editable text box (the phrase still being recognized
  in grey); nothing goes to the computer until you press **send**, so you can pause to think,
  correct a word, or add punctuation with the quick buttons (`. , ? ! :` by default);
- **send** puts the text on the computer's clipboard and pastes it with Ctrl+V where the cursor is,
  so every character arrives, also letters missing from the computer's keyboard layout (e.g.
  Hungarian ő, ű on an English layout). It can be switched to plain typing in the settings;
- the **language button** (e.g. `HU`, `EN`) switches the recognition language with one tap,
  independent of the keyboard. By default it cycles through the languages of your keyboards
  (e.g. Gboard's); a fixed list can be set in the settings;
- listening continues until you press the mic again. On Android 13+ it is one continuous session,
  so the recognizer's start tone does not repeat after every pause.

Recognition is Android's speech recognizer (on Pixel phones the same Google engine as Gboard's
voice typing; online or on-device depending on the language). Needs the microphone permission.

Code: `DictationController.kt`, `MousePadPlugin.kt` (`sendTextViaClipboard()`), `menu_mousepad.xml`,
`activity_mousepad.xml`.

### Screenshots and settings

<table>
<tr>
<td width="33%"><img src="docs/personal/remote-input-hold-button.png" alt="Remote input with the Hold to move with gyroscope button above the mouse buttons"></td>
<td width="33%"><img src="docs/personal/remote-input-dictation.png" alt="Remote input with the dictation panel open: language button HU, microphone, punctuation buttons and the recognized text; the button block moved up"></td>
<td width="33%"><img src="docs/personal/remote-input-settings.png" alt="Remote input settings with Pinch to zoom, Enable gyroscope mouse and Hold a button to use the gyroscope switched on"></td>
</tr>
<tr>
<td align="center"><sub>The hold button</sub></td>
<td align="center"><sub>Dictation, buttons moved up</sub></td>
<td align="center"><sub>The new settings</sub></td>
</tr>
</table>

New settings in **⚙ Remote input settings**: *Pinch to zoom*, *Hold a button to use the gyroscope*
(under *Enable gyroscope mouse*), *Dictation languages* (empty = the keyboard's languages),
*Quick punctuation buttons*, *Send dictation through the clipboard*.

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
