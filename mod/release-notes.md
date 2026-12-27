GlucyMod is an unofficial build of Glucy (formerly JugglucoNG), based on Glucy @UPSTREAM@. It is not a medical device: base treatment decisions on a glucose meter and on your doctor's advice.

Up to 1.3.3-33 this app was called JugglucoNGmod. It is the same app with a new name and icon: install this version over it, your data and settings stay.

Before you update
-----------------
- Put the same version on the phone and on the watch. They alarm together only when both have it.
- Choose a calm moment. The app has to find the sensor again after an update, so the next reading may take a few minutes.
- Glucy 1.3.4 calculates calibration in a new way. If you calibrate, the numbers may differ a little from the ones you are used to: compare them with a glucose meter first.
- If you had set your own "Re-arm margin" for an alarm, check it: in mmol/L Glucy 1.3.4 puts the standard value back (a 0 stays 0).

What is new since 1.3.3-33
--------------------------
- Everything the author has added in Glucy 1.3.4.
- The phone and the watch alarm together. Stop the alarm on one of them and both go quiet.
- Alert pause: silence the lows, the highs or all alarms for 10 minutes to 24 hours.
- Calibration reminder for Sibionics GS1: only when a calibration is due and glucose is steady.
- MiniMed 740G, 770G, 780G pump: its own signals (low reservoir, time to change the set and others) are shown on the phone, warnings repeat while their cause lasts, and a small Bluetooth helper keeps Android from forgetting the pump.
- Nightscout: after an outage doses, meals and basal follow the readings within minutes, not hours.
- Always-on display of the phone: a red "!" when the pump needs you, a white drop when a calibration is due.

All changes with dates: https://github.com/lbarmen/GlucyMod/blob/@SHA@/mod/CHANGES.md

Good to know
------------
- The watch only vibrates, it has no alarm sound.
- Our own watch face is checked on a Galaxy Watch 5 Pro with Wear OS 5. Watches that came out with Wear OS 5 or later, and all watches on Wear OS 6, take only Google's new face format, so they will not offer it. The app on the watch works without it.
- In the phone app, Settings, "Watch", "Wear OS" says "No matching watch app found for this build." This is not an error: that screen knows only the author's own files. Install our watch file with adb.

Files
-----
- @PHONE@ is for the phone, Android 8.0 or newer.
- @WEAR@ is for a Wear OS watch, installed with adb.
- GlucyMod.apk and GlucyMod-wear.apk are the same two files under a name that never changes, for the download buttons. JugglucoNGmod.apk and JugglucoNGmod-wear.apk are the same once more, so that old links still work; this is the last release with them.
- update-manifest.json is for the in-app update.

Signature (SHA-256 of the certificate): @CERT@
Built in GitHub Actions from commit @SHA@
