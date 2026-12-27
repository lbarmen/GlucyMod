GlucyMod is an unofficial build of Glucy (formerly JugglucoNG), based on Glucy @UPSTREAM@. It is not a medical device: base treatment decisions on a glucose meter and on your doctor's advice.

Up to 1.3.3-33 this app was called JugglucoNGmod. It is the same app with a new name and icon. Install this version over it and do not uninstall the old one: your data and settings stay.

Before you update
-----------------
- Make a backup first: Settings, "Backup and restore", "Export", and choose "All history" there: at first only 90 days are chosen. An older version does not install over this one: going back means uninstalling, and that erases the data.
- Put the same version on the phone and on the watch. They alarm together only when both have it. The in-app update changes only the phone: put GlucyMod-wear.apk on the watch yourself, from a computer. The steps: https://github.com/lbarmen/GlucyMod#install
- Choose a calm moment. The app has to find the sensor again after an update, so the next reading may take a few minutes. Open the app and check that new readings arrive, on the watch too.
- Libre 3: if readings do not come back after the update, scan the sensor once with NFC.
- Glucy 1.3.4 calculates calibration in a new way. If you calibrate, the numbers may differ a little from the ones you are used to: compare them with a glucose meter first.
- If you had set your own "Re-arm margin" for an alarm, check it: in mmol/L Glucy 1.3.4 puts the standard value back (a 0 stays 0).
- Statistics of several days will show more hours outside the range than before: Glucy 1.3.4 adds them up over the whole period, older versions showed an average day. The percentages are counted as before.

What is new since 1.3.3-33
--------------------------
- Everything new in Glucy 1.3.4.
- The phone and the watch alarm together. Stop the alarm on one of them and both go quiet.
- Alert pause: silence the lows (very low too), the highs, or both together with your custom alerts, for 10 minutes to 24 hours. "Signal Loss" and "Missed Reading" are never paused.
- Calibration reminder for Sibionics GS1: only when a calibration is due and glucose is steady, between 9:00 and 21:00. It is on from the start, even if you have never calibrated. The switch is in Settings, "Calibration reminder".
- MiniMed 740G, 770G, 780G pump: its own signals (low reservoir, time to change the set and others) come to the phone as silent notifications, and warnings repeat while their cause lasts.
- An optional Bluetooth helper makes it less likely that Android forgets the pump. Install it from the "Pump" window. When it is needed it restarts Bluetooth, so the sensor, the watch and headphones drop for a moment.
- Nightscout: after an outage doses, meals and basal follow the readings within minutes, not hours.
- Always-on display of the phone: a red "!" when the pump needs you, a white drop when a calibration is due.

All changes with dates: https://github.com/lbarmen/GlucyMod/blob/@SHA@/mod/CHANGES.md

Good to know
------------
- The watch only vibrates, it has no alarm sound.
- Our own watch face is checked on a Galaxy Watch 5 Pro with Wear OS 5. Watches that came out with Wear OS 5 or later, and all watches on Wear OS 6, take only Google's new face format, so they will not offer it. The app on the watch works without it.
- For the watch to get readings and to alarm together with the phone, the link between them must be on. On the phone open Settings, "Watch", "Wear OS" once: this turns it on. The line "No matching watch app found for this build." there is not an error: that screen knows only the author's own files, ours are installed with adb.

Files
-----
- @PHONE@ is for the phone, Android 8.0 or newer.
- @WEAR@ is for a Wear OS watch, installed with adb.
- GlucyMod.apk and GlucyMod-wear.apk are the same two files under a name that never changes, for the download buttons. JugglucoNGmod.apk and JugglucoNGmod-wear.apk are the same once more, so that old links still work; this is the last release with them.
- update-manifest.json is for the in-app update.

Signature (SHA-256 of the certificate): @CERT@
Built in GitHub Actions from commit @SHA@
