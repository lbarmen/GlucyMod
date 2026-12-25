# <img src="/mod/screenshots/app-icon.png" alt="" width="40" align="top"> GlucyMod

**Unofficial build of [Glucy](https://github.com/ctqvva/Glucy), formerly JugglucoNG,** for Android phones and Wear OS
watches: the same app, plus a direct Bluetooth link to a MiniMed 7xx pump and an own watch face.
It is not made by the author of Glucy. Do not report problems of this build to the Glucy or Juggluco authors.

Up to mod-1.3.3-33 this build is called JugglucoNGmod, in the app and in the file names. A newer one installs over it
and keeps the data and the settings.

> [!WARNING]
> **Not a medical device.** The app is not certified. Readings and alarms may be wrong or may not arrive.
> Base treatment decisions on your own glucose meter and on your doctor's advice. Use at your own risk
> (GPL-3.0, sections 15–16).

<p align="center">
  <img src="/mod/screenshots/watch-face.png" alt="The GlucyMod watch face: glucose, arrow, change, reading age, the pump's active insulin, a 3 h chart with the forecast" height="300">
  &nbsp;
  <img src="/mod/screenshots/pump-window.png" alt="The Pump window: the pump's active insulin, reservoir, battery and basal, permanent operation, warning delay" height="300">
</p>
<p align="center"><sub>Made-up values. Left: our watch face. Right: the "Pump" window on the phone.</sub></p>

<!-- download-links:start (the buttons always lead to the latest release: releases/latest/download/<fixed name>,
     copies that mod/publish-candidate.py puts into every release since mod-1.3.3-33; nothing to edit at a release) -->
<p align="center">
  <a href="https://github.com/lbarmen/JugglucoNGmod/releases/latest/download/JugglucoNGmod.apk"><img src="/mod/screenshots/download-phone.png" alt="Download JugglucoNGmod for an Android phone (APK)" height="60"></a>
  &nbsp;
  <a href="https://github.com/lbarmen/JugglucoNGmod/releases/latest/download/JugglucoNGmod-wear.apk"><img src="/mod/screenshots/download-watch.png" alt="Download JugglucoNGmod for a Wear OS watch (APK)" height="60"></a>
</p>
<p align="center"><sub>The latest version ·
<a href="https://github.com/lbarmen/GlucyMod/releases/latest">What is new</a> ·
<a href="https://github.com/lbarmen/GlucyMod/releases">All releases</a> · how to install — below</sub></p>
<!-- download-links:end -->

## What is different from Glucy

- **MiniMed 740G, 770G, 780G pump over Bluetooth**, in place of the MiniMed Mobile app: no cloud and no sign-in.
  Read only: the app sends the pump no doses and no settings. Pump boluses and carbs go to the journal, the real
  basal to the chart, the pump's active insulin to the main screen and the watch face, and all of it to Nightscout.
  Checked by us on one pump of the family; the other models only by what OpenMinimed reports.
- **Own watch face** for Wear OS (checked on a Galaxy Watch 5 Pro): glucose in range colour, arrow, change over
  5 min, reading age in seconds, a 1, 3 or 6 h chart with the forecast, the pump's active insulin, phone and watch
  battery. The phone's alarm settings come to the watch; heart rate and steps go from the watch to the phone.
- **Phone always-on display and a home-screen widget** in the same look: number, arrow, change, 3 h of dots, the
  pump's active insulin.
- **Installs next to the official app**: own package name and signing key, an orange "M" on the icon, in-app update
  from the releases of this repository.

All differences are in the table below; every change with its date is in [mod/CHANGES.md](/mod/CHANGES.md).

## Install
The buttons above download the files of [the latest release](https://github.com/lbarmen/GlucyMod/releases/latest).
- Phone: `GlucyMod-<version>.apk` (`JugglucoNGmod-<version>.apk` up to 1.3.3-33). Open it on the phone and allow
  installing from that app. Later versions: Settings → "App updates" → "Check automatically"; nothing downloads or
  installs on its own.

  <img src="/mod/screenshots/app-icon.png" alt="The GlucyMod icon: the Glucy icon with an orange M badge" width="64" align="left"> In the list of apps look for **GlucyMod**: the Glucy icon with an orange "M" in the corner. The
  official Glucy, if installed, stays next to it without the "M".<br clear="left">

- Watch: `GlucyMod-<version>-wear.apk`. Install it with adb over the watch's "Wireless debugging"
  (`adb install -r GlucyMod-<version>-wear.apk`); the watch has no in-app update. The phone and the watch should
  run the same version.

Each release is built in GitHub Actions from the tagged commit; the SHA-256 of the signing certificate is in the
release text and in [`mod/mod-cert.sha256`](/mod/mod-cert.sha256).

## Before you pair the pump
<img src="/mod/screenshots/pump-pairing.png" alt="The first step of the pump pairing wizard: what to know before you start" align="right" width="270">

- MiniMed Mobile has to be unpaired from the pump. Then the CareLink cloud (reports for the doctor, family
  following the data) gets no more data, and the pump's notifications no longer come to the phone: the pump beeps
  by itself.
- Make dose decisions by the pump's own screen.
- Not checked yet: SmartGuard auto mode and filling the reservoir. Their records may not reach the journal, or may
  come in as boluses.
- For now do not delete pump records by hand, neither in the app's journal nor in Nightscout: the basal may come back
  as a second record.
- The pump's key database is downloaded from OpenMinimed's public page when the pairing starts, or loaded from a file.
- Without a paired pump nothing changes except the "Pump" row in the settings.

The pairing wizard is in the "Pump" window (settings, next to Nightscout; also a shortcut on the app icon).

<br clear="right">

## All differences

<details>
<summary>The table: what Glucy has, what GlucyMod has, since which version</summary>

| What | Glucy (as JugglucoNG 1.3.2-Alpha) | GlucyMod | Since |
|---|---|---|---|
| MiniMed 7xx pump (740G, 770G, 780G) | — | read directly over Bluetooth, read only, no cloud: pump boluses and carbs in the journal, the real basal on the chart (a pump stop is a gap with a note), sent to Nightscout; active insulin as on the pump (the pump's number carried on between readings by its curve, the active insulin time set as on the pump, self-check) or by the app's insulin; "Pump" window and pairing wizard in the author's style; warnings "No pump data for over N min", "Pump records are not saved", "The phone forgot the pump", repeated while the cause lasts; the pump's signals (low reservoir, time to change the set, blocked delivery and others) in the notification shade without a sound (checked by us on one pump of the family) | 1.3.3-27 |
| Pump pairing insurance | — | the Bluetooth helper, a small second app inside the phone APK, restarts Bluetooth before Android erases the pump's pairing; installed from the "Pump" window | after 1.3.3-33 |
| Own watch face | the author's face | own face on the whole circle: glucose, arrow, change, age in seconds, 1/3/6 h chart with hour lines and the phone's own forecast line (the one on its always-on display), both batteries, the date with the weekday, the pump's active insulin; dim screen brightness 70–100 %; while it is on, the author's complications are not refreshed on every reading (less battery); the author's face stays as "GlucyMod classic" | 1.3.3-11 |
| Wear OS watch face | cannot be added: "String resource ID #0x0" | can be added and works | 1.3.2-2 |
| Alarms on the watch | worked out by the watch itself, so the phone and the watch may alarm apart; only on/off of each alarm comes from the phone; buttons 52 dp | together with the phone: the phone's alarm vibrates on the watch until it is stopped on either; without the phone the watch alarms by itself; the phone's alarm settings come to the watch; vibration only; own alarm screen with large buttons; "Snooze alarm" app entry for a watch button snoozes on the watch and the phone | 1.3.3-11 |
| Alert pause | each alert on its own | "Alert pause" in Settings: the lows, the highs or all of them at once, for 10 min to 24 h; a red line warns of a pause of the lows longer than 2 hours | after 1.3.3-33 |
| Calibration reminder | — | for Sibionics GS1: only when a calibration is due, in the daytime, while the glucose is steady, at most one a day, repeated when not answered | after 1.3.3-33 |
| Nightscout after an outage | readings at once; doses and meals up to four hours later | doses, meals and the pump's basal follow the readings within minutes | after 1.3.3-33 |
| Glucose missed on the watch | — | filled in from the phone after the watch was away from it (up to 72 h) | 1.3.3-11 |
| Heart rate and steps | — | from the watch to the phone: the "GlucyMod watch" screen; off by default (switch on the watch's health page), at most every 30 min when on | 1.3.3-11 |
| Always-on display (phone) | number and arrow drift to the side when the chart is on; chart with a filled target band | in the look of the watch face's dim mode: number centred, arrow, change, reading time, the pump's active insulin and reservoir, 3 h of dots, forecast; refreshes on Samsung's always-on screen too; slow drift against burn-in; a red "!" while the pump needs the person, a white drop while a calibration is due | 1.3.3-27 |
| Home-screen widget | a card with a 6 h chart (not transparent), and the number with arrow | a third widget in the xDrip look: transparent, number in range colour, arrow, change over 5 min, "N min ago", 3 h of dots, the pump's active insulin and reservoir; settings window with a live preview | 1.3.3-10 |
| Install | — | own package name `tk.glucodata.ng.mod`: installs next to the official app, not over it | 1.3.2-2 |
| Name and icon | Glucy, the author's icon | "GlucyMod" in every text and language of the app; the author's icon with an orange "M" badge | after 1.3.3-33 (JugglucoNGmod since 1.3.3-11) |
| Signing | upstream key | own key, fingerprint in [`mod/mod-cert.sha256`](/mod/mod-cert.sha256) | 1.3.2-2 |
| In-app update | — | from the releases of this repository: Settings → "App updates"; phone only | 1.3.2-2 |
| Clone mode, BloodControl service (for AiDEX) | present | do not work: they need the author's secrets | 1.3.2-2 |

A row is added when the change has been checked on a phone or a watch and merged into `main`.
</details>

Two apps on one sensor interfere with each other: connect a sensor to one of them only.

## Questions, bugs and ideas
Write them in [Issues](https://github.com/lbarmen/GlucyMod/issues) of this repository. If a problem also happens
in the official app, report it to [Glucy Issues](https://github.com/ctqvva/Glucy/issues), checked with the
official app. Issues are public: cut glucose values, insulin doses, sensor serial numbers and your Nightscout address
out of logs and screenshots.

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
