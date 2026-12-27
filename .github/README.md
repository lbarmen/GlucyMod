# <img src="/mod/screenshots/app-icon.png" alt="" width="40" align="top"> GlucyMod

**Unofficial build of [Glucy](https://github.com/ctqvva/Glucy), formerly JugglucoNG,** an app that reads continuous
glucose sensors (CGM) on Android phones and Wear OS watches. It is the same app, plus a direct Bluetooth link to a
MiniMed 7xx pump, alarms that the phone and the watch give together, and its own watch face.
It is not made by the author of Glucy. Do not report problems of this build to the Glucy or Juggluco authors.

Up to 1.3.3-33 this build was called JugglucoNGmod. Install the new version over it and do not uninstall the old one:
the data and the settings stay. Read "Before you update" in the
[release text](https://github.com/lbarmen/GlucyMod/releases/latest) first.

> [!WARNING]
> **Not a medical device.** The app is not certified. Readings and alarms may be wrong or may not arrive.
> Base treatment decisions on your own glucose meter and on your doctor's advice. Use at your own risk
> (GPL-3.0, sections 15–16).

<p align="center">
  <img src="/mod/screenshots/watch-face.png" alt="The GlucyMod watch face: glucose, arrow, change, reading age, the pump's active insulin, a 3 h chart with the forecast" height="300">
  &nbsp;
  <img src="/mod/screenshots/pump-window.png" alt="The Pump window: the last reading of the pump with active insulin, reservoir, battery and basal, and the settings of the active insulin" height="300">
</p>
<p align="center"><sub>Made-up values. Left: our watch face. Right: the "Pump" window on the phone.</sub></p>

<!-- download-links:start (the buttons always lead to the latest release: releases/latest/download/<fixed name>,
     copies that mod/publish-candidate.py puts into every release since mod-1.3.4-51; nothing to edit at a release) -->
<p align="center">
  <a href="https://github.com/lbarmen/GlucyMod/releases/latest/download/GlucyMod.apk"><img src="/mod/screenshots/download-phone.png" alt="Download GlucyMod for an Android phone (APK)" height="60"></a>
  &nbsp;
  <a href="https://github.com/lbarmen/GlucyMod/releases/latest/download/GlucyMod-wear.apk"><img src="/mod/screenshots/download-watch.png" alt="Download GlucyMod for a Wear OS watch (APK)" height="60"></a>
</p>
<p align="center"><sub>The latest version ·
<a href="https://github.com/lbarmen/GlucyMod/releases/latest">What is new</a> ·
<a href="https://github.com/lbarmen/GlucyMod/releases">All releases</a> · how to install — below</sub></p>
<!-- download-links:end -->

## What is different from Glucy

- **MiniMed 740G, 770G, 780G pump over Bluetooth**, in place of the MiniMed Mobile app: no cloud and no sign-in.
  Read only: the app sends the pump no doses and no settings. Pump boluses and carbs go to the journal, the real
  basal to the chart, and all three to Nightscout; the pump's active insulin is on the main screen and the watch face.
  Checked by us on one pump of the family; the other models only by what OpenMinimed reports.
- **The phone and the watch alarm together**: stop the alarm on one of them and both go quiet. The watch only vibrates,
  it has no alarm sound. "Alert pause" silences the lows (very low too), the highs, or both together with your custom
  alerts, for 10 minutes to 24 hours; "Signal Loss" and "Missed Reading" are never paused. A reminder says when a
  Sibionics GS1 sensor is due for a calibration.
- **Own watch face** for Wear OS: glucose in range colour, arrow, change over 5 min, reading age, a 1, 3 or 6 h chart
  with the forecast, the pump's active insulin, phone and watch battery. Checked on a Galaxy Watch 5 Pro with
  Wear OS 5. Watches that came out with Wear OS 5 or later, and all watches on Wear OS 6, take only Google's new face
  format and do not offer it; the app on the watch works without it.
- **Phone always-on display and a home-screen widget** in the same look: number, arrow, change, 3 h of dots, the
  pump's active insulin.
- **Installs next to the official app**: own package name and signing key, an orange "M" on the icon, in-app update
  from the releases of this repository.

All differences are in [the table below](#all-differences); every change with its date is in
[mod/CHANGES.md](/mod/CHANGES.md).

## Install
The buttons above download `GlucyMod.apk` for the phone and `GlucyMod-wear.apk` for the watch. In
[the latest release](https://github.com/lbarmen/GlucyMod/releases/latest) the same two files also stand with the version
in the name.
- **Phone**, Android 8.0 or newer: open the file on the phone and allow installing from that app. Later versions:
  Settings → "App updates" → "Check automatically"; nothing downloads or installs on its own.

  <img src="/mod/screenshots/app-icon.png" alt="The GlucyMod icon: the Glucy icon with an orange M badge" width="64" align="left"> In the list of apps look for **GlucyMod**: the Glucy icon with an orange "M" in the corner. The
  official Glucy, if installed, stays next to it without the "M". GlucyMod starts empty: the data and the settings of the
  official app do not come over by themselves.<br clear="left">

- **Watch**, Wear OS: install the file from a computer with [adb](https://developer.android.com/tools/adb), the watch and
  the computer on the same Wi-Fi. The watch has no in-app update: a new version goes the same way.
  1. On the watch turn on the developer options, and in them "ADB debugging" and "Wireless debugging"
     ([how to do it](https://developer.android.com/training/wearables/get-started/debug-wifi)). Then choose
     "Pair new device".
  2. On the computer, in the folder with the file, run these three one after another. The first takes the address and
     the code from "Pair new device", the second the address from the "Wireless debugging" page: its port is another
     one. Pairing is needed once: for a later version run only the last two.
     ```
     adb pair <address:port>
     adb connect <address:port>
     adb install -r GlucyMod-wear.apk
     ```
  3. Turn "Wireless debugging" off again: it drains the watch's battery.
  4. Open GlucyMod on the watch once and allow what it asks for.
  5. On the phone open Settings → "Watch" → "Wear OS" once: this turns the link to the watch on. Without it the watch
     gets no readings from the phone and the two do not alarm together. "No matching watch app found for this build."
     there is not an error: that screen looks only for the author's files.
- The phone and the watch should run the same version: they alarm together only then.
- Two apps on one sensor interfere with each other: connect a sensor either to GlucyMod or to the official app.

Each release is built in GitHub Actions from the tagged commit; the SHA-256 of the signing certificate is in the
release text and in [`mod/mod-cert.sha256`](/mod/mod-cert.sha256).

## Before you pair the pump
<img src="/mod/screenshots/pump-pairing.png" alt="The first step of the pump pairing wizard: what to know before you start" align="right" width="250">

- MiniMed Mobile has to be unpaired from the pump. Then the CareLink cloud (reports for the doctor, family
  following the data) gets no more data, and the pump's alarms no longer sound on the phone: its signals come only as
  silent notifications, up to 10 minutes late. The pump itself beeps as before.
- Make dose decisions by the pump's own screen.
- Not checked yet: SmartGuard auto mode and filling the reservoir. Their records may not reach the journal, or may
  come in as boluses.
- For now do not delete pump records by hand, neither in the app's journal nor in Nightscout: the basal may come back
  as a second record.
- The pump's key database is downloaded from OpenMinimed's public page when the pairing starts, or loaded from a file.
- Without a paired pump the pump part stays idle: it only adds the "Pump" row in the settings and the "Pump" shortcut
  on the app icon.

The pairing wizard is in the "Pump" window (settings, next to Nightscout; also a shortcut on the app icon).

<br clear="right">

## All differences

<details>
<summary>The table: what Glucy has, what GlucyMod has, since which version</summary>

| What | Glucy 1.3.4-Alpha | GlucyMod | Since |
|---|---|---|---|
| MiniMed 7xx pump (740G, 770G, 780G) | — | read directly over Bluetooth, read only, no cloud: pump boluses and carbs in the journal, the real basal on the chart (a pump stop is a gap with a note), sent to Nightscout; active insulin as on the pump (the pump's number carried on between readings by its curve, the active insulin time set as on the pump, self-check) or by the app's insulin; "Pump" window and pairing wizard in the author's style; warnings "No pump data for over N min", "Pump records are not saved", "The phone forgot the pump", repeated while the cause lasts; the pump's signals (low reservoir, time to change the set, blocked delivery and others) in the notification shade without a sound; the pump's and the calibration's warnings stay on top of the ordinary notifications (checked by us on one pump of the family) | 1.3.3-27; the signals and the repeated warnings 1.3.4-51 |
| Pump pairing insurance | — | the Bluetooth helper, a small second app inside the phone APK, restarts Bluetooth before Android erases the pump's pairing, and also when another app's Bluetooth server stands in front of ours; installed from the "Pump" window | 1.3.4-51 |
| Own watch face | the author's face, drawn by the app; a second one for Wear OS 6 only | own face on the whole circle: glucose, arrow, change, reading age (in seconds while it is under 2 min and the screen is lit), 1/3/6 h chart with hour lines and the phone's own forecast line (the one on its always-on display), both batteries, the date with the weekday, the pump's active insulin; dim screen brightness 70–100 %; while it is on, the author's complications are not refreshed on every reading (less battery); checked on Wear OS 5, not offered by watches that came out with Wear OS 5 or later and by watches on Wear OS 6 | 1.3.3-11 |
| The author's watch face | could not be added in 1.3.2: "String resource ID #0x0"; later versions not checked by us | can be added and works, as "GlucyMod classic" (checked on Wear OS 5) | 1.3.2-2 |
| Alarms on the watch | worked out by the watch itself, so the phone and the watch may alarm apart; the phone's alarm settings come to the watch, sound and vibration too; snooze and dismiss are shared; buttons 52 dp | together with the phone: the phone's alarm vibrates on the watch until it is stopped on either; without the phone the watch alarms by itself; vibration only; own alarm screen with large buttons; "Snooze alarm" app entry for a watch button snoozes on the watch and the phone | 1.3.3-11; together with the phone 1.3.4-51 |
| Alert pause | "Preemptive snooze" of the lows and/or highs for 15–120 min; "Quiet window" silences alarms for a chosen time, one still active after 10 min sounds anyway | "Alert pause" in Settings: the lows (very low too), the highs, or both with the custom alerts, for 10 min to 24 h; "Signal Loss" and "Missed Reading" are never paused; a red line warns of a pause of the lows longer than 2 hours | 1.3.4-51 |
| Calibration reminder | — | for Sibionics GS1: only when a calibration is due, in the daytime, while the glucose is steady, at most one a day, repeated when not answered | 1.3.4-51 |
| Nightscout after an outage | readings at once; doses and meals up to four hours later | doses, meals and the pump's basal follow the readings within minutes | 1.3.4-51 |
| Heart rate and steps | on the phone, from Health Connect: steps, workouts, heart rate and more; off until you allow it | from the watch to the phone: the "GlucyMod watch" screen; off by default (switch on the watch's health page), at most every 30 min when on | 1.3.3-11 |
| Always-on display (phone) | number, arrow and optionally the change, drifting to the side when the chart is on; chart with a filled target band; refreshes on Samsung's always-on screen too (method taken from GlucyMod) | in the look of the watch face's dim mode: number centred, arrow, change, reading time, the pump's active insulin and reservoir, 3 h of dots, forecast; an old reading shows "—" and the time of the last value; slow drift against burn-in; a red "!" while the pump needs the person, a white drop while a calibration is due | 1.3.3-27; the two marks 1.3.4-51 |
| Home-screen widget | a card with a 6 h chart (not transparent), and the number with arrow | a third widget in the xDrip look: transparent, number in range colour, arrow, change over 5 min, "N min ago", 3 h of dots, the pump's active insulin and reservoir; settings window with a live preview | 1.3.3-10 |
| Install | — | own package name `tk.glucodata.ng.mod`: installs next to the official app, not over it | 1.3.2-2 |
| Name and icon | Glucy, the author's icon | "GlucyMod" in every text and language of the app; the author's icon with an orange "M" badge | 1.3.4-51 (JugglucoNGmod since 1.3.3-11) |
| Signing | upstream key | own key, fingerprint in [`mod/mod-cert.sha256`](/mod/mod-cert.sha256) | 1.3.2-2 |
| In-app update | from the author's releases (backup: SourceForge); can also install and update the watch app from the phone | from the releases of this repository: Settings → "App updates", automatic checking is off until you turn on "Check automatically"; phone only, the watch setup on the phone does not find this build | 1.3.2-2 |
| Clone mode, BloodControl service (for AiDEX) | present | BloodControl does not work: it needs the author's keys; Clone mode goes without the author's relay servers and is not tested by us | 1.3.2-2 |

A row is added when the change has been checked on a phone or a watch and merged into `main`.
</details>

## Questions, bugs and ideas
Write them in [Issues](https://github.com/lbarmen/GlucyMod/issues) of this repository. If a problem also happens
in the official app, report it to [Glucy Issues](https://github.com/ctqvva/Glucy/issues), checked with the
official app. Issues are public: first remove glucose values, insulin doses, sensor serial numbers and your Nightscout
address from logs and screenshots.

## More
- [mod/CHANGES.md](/mod/CHANGES.md) — changes by version, with dates and checks.
- [mod/README.md](/mod/README.md) — build, version number, libraries taken from the author's APK.
- [mod/HOOKS.md](/mod/HOOKS.md) — the few marked lines in the author's files; everything else of ours lives in its
  own files, so Glucy updates merge easily.
- What the app itself can do — the [author's README](/README.md).

## Credits and license
[Glucy](https://github.com/ctqvva/Glucy), formerly JugglucoNG — [ctqvva](https://github.com/ctqvva) and contributors;
[Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes, Glucy grew out of it. Thanks to them for
the open code. License: GPL-3.0, as the original ([LICENSE.txt](/LICENSE.txt)); the sources of each version are the
tag `mod-…` in this repository.
