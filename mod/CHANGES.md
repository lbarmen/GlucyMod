# Changes in GlucyMod

What differs from Glucy (JugglucoNG until its 1.3.4), by version (GPL-3.0 requires marking changes with a date). Up to
mod-1.3.3-33 this build was called JugglucoNGmod; the entries of that time keep the names they were written with.
Changes in the author's code: 0 files, unless stated otherwise (see HOOKS.md).
In short, how MOD differs for the user: the table on the [front page](/.github/README.md).

A version is a tag `mod-<Glucy version>-<our number>` on `main`; it is set after a check on a phone or a watch.
Each version has two lists: "For the user" - what is visible in the app, "Build and checks" - everything else.
A new line goes into the "After …" section, in the same pull request (PR) as the change itself.
Before a release the section gets the name of its tag and a short list for people on top, "In short".

## After mod-1.3.4-51 (in `main`, no tag yet)
For the user:
- 2026-12-28 — "Signal Loss" and "Missed Reading": once dismissed, on the phone or on the watch, the watch says nothing
  more about them until a reading comes again, as long as the phone is in reach. Until now it could vibrate once more by
  itself 10 to 18 minutes after the dismissal.
- 2026-12-28 — the settings of the phone's built-in alerts reach the watch by the author's own transfer (his 1.3.4 has
  one); ours, which did the same for a part of them, is removed. He sends an edit once and does not learn whether it
  arrived, so we send his packet again: 10 seconds after the last edit, with the next 5-minute message when it did not get
  through or the watch was away, and once an hour. The watch's own alarms still only vibrate. What his transfer does not
  bring comes in a small message of ours: how strong they vibrate (he leaves that to each device, and the watch has no
  screen for it) and the repeat "Constantly", which his watch app takes for "every 5 minutes". Update the watch and the
  phone together: with an older app on one of them the watch may keep older alert settings.
- 2026-12-28 — an alert tested on the phone shows its sample value on the watch too, not the current glucose.
- 2026-12-28 — our block on the phone's lock screen: the forecast line takes the doses in as soon as the app has loaded
  them; until now it was drawn without them for up to a minute after the app's start. On Samsung's dimmed always-on
  display they may still show a minute later: it takes a new picture at most every 40 seconds.
- 2026-12-28 — the phone app no longer asks for "Phone" and "Files": a library the author's app uses brought these
  permissions in and nobody used them.
- 2026-12-28 — the calibration reminder counts the points of the author's automatic calibration by a connected glucose
  meter as well (it is off by default).

Build and checks:
- 2026-12-28 — our own check for holes in the watch's history stays next to the author's new one: after a full pass his
  rests for 6 hours, and a hole could stay that long (`HistoryGapFill.kt` tells when ours can go).
- 2026-12-28 — six more of the author's test scripts run in `mod-sync.yml` (Clarity, glucose meter records, LibreView and
  Libre 3 history, Libre 3 lifetime); the merge report keeps the list of his releases when a nightly tag of his is gone.
- 2026-12-28 — a language new to the author's watch app can no longer give his watch face and ours one name; the APK check
  compares the names in every language and looks for the permissions the phone app must not ask for.

## mod-1.3.4-51 — 2026-12-28 (based on Glucy 1.3.4-Alpha; the first release under the name GlucyMod; candidate 51 from
`main` 89cae922c, the same app code as build 49 on the owner's phone and watch since 2026-12-27; not installed on the
phone, by the owner's word: its own files passed the phone and watch emulators)
In short:
- the app is called GlucyMod, was JugglucoNGmod; it installs over the old one, the data and the settings stay;
- everything of the author's 1.3.4 underneath, the new calibration calculation included;
- the phone and the watch alarm together, and an alarm stopped on one of them is stopped on both;
- "Alert pause": the lows, the highs, or both with the custom alerts are silent for 10 minutes to 24 hours ("Signal
  Loss" and "Missed Reading" are never paused);
- a calibration reminder for Sibionics GS1, only when a calibration is due and the glucose is steady;
- the pump: its own signals on the phone as silent notifications, warnings that repeat while the cause lasts, an optional
  Bluetooth helper that keeps Android from erasing the pairing;
- Nightscout: after an outage doses, meals and the basal follow the readings within minutes.

For the user:
- 2026-12-04 — the phone's always-on display drifts slowly against burn-in: the whole block moves a pixel a minute by
  the clock, 8 dp up and down, the number 7 dp sideways, the values and dashes of the target lines a little too, on top
  of the author's own burn-in steps.
- 2026-12-05 — the watch face names the pump's active insulin: "IOB 2.3" instead of "2.3 U", as the always-on display
  and the widget do.
- 2026-12-05 to 2026-12-17 — pump pairing insurance. Android erases the pump's pairing when the pump connects but the
  link is not secured within about 30 seconds. The Bluetooth helper, a small second app (inside the phone APK, installed
  from the "Pump" window, no icon, answers only our app), restarts Bluetooth 25 seconds after such a connection, every
  time it happens, at least 20 seconds apart. The moment of the connection is kept over a restart of our app. A silent
  notification tells of three and more restarts within 10 minutes. "Check now" tries the helper, "Automatic" switches
  it off.
- 2026-12-06 — calibration reminder for Sibionics GS1: a notification only when a calibration is due - a one-point check
  every 3 days (can be changed) or a point at a low, medium or high level that has no fresh one. Only in the daytime
  window, while the glucose is steady, at most one a day; "Later 2 h", "Not today", "Settings". A calibration entered
  while it is up silently turns it into the result: fine, or a difference with a second point within 12 hours.
- 2026-12-07 — the pump away for 10 minutes: the app starts its call for the pump anew (once the pump stayed away for 81
  minutes although Android had confirmed the call).
- 2026-12-07 — repeats: "No pump data", "Pump records are not saved", "The phone forgot the pump" and the helper's
  "Bluetooth is off" come again with their sound while the cause lasts (off, 15 min to 4 h, 1 h by default). A
  calibration reminder left without an answer comes again too (30 min to 4 h, 1 h and 3 times by default).
- 2026-12-09 — pump signals: what the pump signalled (low reservoir, time to change the set, blocked delivery and
  others) is in the phone's notification shade without a sound, each signal once, up to 10 minutes after the pump.
- 2026-12-11 — the phone and the watch alarm together. Until now each of them worked out its alarms by itself, from
  its own copy of the readings, so one could alarm without the other. Now the phone decides and tells the watch at
  once: the watch vibrates until the alarm is snoozed or dismissed on either of them or it is over - 5 minutes, a minute
  of rest and again (until now it vibrated as long as the phone rings, up to a minute). The watch's
  own alarm waits up to 30 s for the phone's word; when the phone does not answer (out of reach, off), the watch
  alarms by itself as before. The phone's test button and custom alerts reach the watch as well. No sound on the
  watch, as before; the phone's sound is unchanged. Both the phone and the watch app need this version; with an older
  one on either side everything stays as it was. One line in the author's file (hook `alarm-lead`).
- 2026-12-12 — alert pause, as in xDrip: the "Alert pause" row in Settings, right under "Alerts and alarms", opens a
  sheet with a wheel (10 to 60 min by 10, then by 30 min up to 24 h, "until 14:30" next to it) and three buttons:
  pause the lows (low, very low, low soon, falling fast), the highs (high, very high, high soon, high for long,
  rising fast) or all (both and the custom alerts). "Signal Loss", "Missed Reading", "Signal restored" and "Sensor
  Expiry" are never paused. A pause of the lows longer than 2 hours shows a red line. The author's own snooze does the
  silencing, so the alert sounds on the next reading once the pause ends, and with the phone-watch alarm logic the watch
  stays silent too; an alarm of the group that sounds when it is pressed stops at once, on the watch too.
  While a pause lasts a quiet notification says what is paused and until when, with "Turn on"; its end is noted for
  10 minutes. The row shows the pause too. One hook (`snooze-settings`).
- 2026-12-24 — Nightscout: after an outage (no internet, the server down) boluses, meals, the pump's basal and notes go
  out right after the readings. Nothing was lost before either, but after a failed try the app waited 15 min, then up to
  four hours before the next one, while glucose was tried every minute: the readings of the outage came at once, the
  doses hours later. Now they follow as soon as the server takes the readings again (after a long outage the readings
  need some minutes first); without a sensor they are tried every 5 minutes. An outage no longer uses up the tries of a
  deletion, and an entry whose record is gone from the server (deleted on the site, the server put back from a backup)
  is created there again when it changes, instead of holding up everything after it. When a server that works refuses
  an entry, the waits stay as they were. Six hooks (`ns-retry-*`) in three of the author's files.
- 2026-12-25 — the pump's and the calibration's notifications stay at the top of the ordinary ones; they got lost among
  the others. Warnings about the pump, the pump signals and the calibration reminder have new channels of high importance
  (what was chosen on the old ones - off, silent, another sound - is taken over), are never folded into one row and move
  up again, silently, every 10 minutes while they hang; where it is known when the cause began the header says "since
  14:05", else it keeps the time of the first showing. Android 15 and later order a section by time alone: there a newer
  ordinary notification stands above ours until the next move, for about 10 minutes. Calls, the player and conversations
  of messengers keep their places above: Android leaves an app no way past them. The pump signals stay without sound.
  Service messages (an update of the Bluetooth helper, OMRON connect) are on "Pump: other".
- 2026-12-25 — another app's Bluetooth server in front of ours ("turn Bluetooth off and on now"): the Bluetooth helper
  restarts Bluetooth about half a minute later every time (until now once a day), and once more when that did not help.
  Later restarts of the same case come once an hour. While the pump is connected and works its link is not broken and
  nobody is called: all this comes as soon as the pump leaves. When the restarts did not help, or there is no helper or it
  is switched off, the notification sounds and pops up once a minute until the cause is gone (until now once), with the
  buttons "Restart Bluetooth" (without the helper - "Bluetooth settings") and "Mute 1 h" for the sound alone. When the
  helper was to do it and could not (it was removed, Bluetooth did not turn off), a silent notification says why once
  that is over.
- 2026-12-25 — two marks on the phone's always-on display: a red "!" at the pump's data while the pump needs the person
  (Bluetooth has to be restarted, has been off for 1.5 minutes, or the phone forgot the pump), and a white drop left of the
  glucose while the calibration reminder waits for an answer and the glucose is steady enough for it. At a text size that
  makes the number wider than the screen it shrinks; until now its first digit was cut off.
- 2026-12-25 — based on the author's 1.3.4-Alpha (his app is called Glucy now; our name stays until the next change).
  Ours on top of it: the watch's own alarms still only vibrate - his new transfer of the phone's alert settings to the
  watch brings the phone's sound and vibration, and the watch turns them back at once; the phone tells the watch "no
  alarm" only with a fresh reading of its own, otherwise the watch decides by itself; a test alarm on the watch shows its
  sample value, not the current glucose; on the always-on display a stale reading shows "—" and the time of the last
  value (his text now gives the age, which a frozen Samsung screen would keep showing); putting the always-on window up
  again on Samsung is now his (taken from ours), ours is removed; the icon takes his new picture, background and
  one-colour layer, with our "M".
- 2026-12-25 — a new name after the author's: GlucyMod, was JugglucoNGmod. It is in the list of apps, in every text of the
  app in all its languages, in the word next to the icon on the welcome screen and at the bottom of Settings (with "Based on
  Glucy (JugglucoNG)" under it), on the watch and in its list of watch faces ("GlucyMod", "GlucyMod classic"). The
  one-colour icon has our "M" too. Only the name changes: the package, the key, the data and the settings are the same,
  it installs over JugglucoNGmod. The Bluetooth helper keeps its old name until its own next version. This repository is
  `lbarmen/GlucyMod` now; GitHub leads the old address here, so the in-app update of the installed versions goes on.

Build and checks:
- 2026-12-27 — the release text tells first what to know before an update; one line a paragraph, because the app shows it
  as plain text. The fixed-name copies for the download buttons are `GlucyMod.apk` and `GlucyMod-wear.apk`; this release
  carries them under the old name too, the last one that does (`mod/publish-candidate.py`). New pictures of the "Pump"
  window and of its pairing wizard on the front page. The push of the release's tag may take half an hour (was 5
  minutes): the owner's local lock checks every commit of ours before a push and needs 6 minutes by now. The daily
  reminder about blocks on test counts a joint branch as merged when each of its commits is in `main` by content: two
  such branches kept it red.
- 2026-12-25 — our name and mark are put in by the build, not by edits of the author's files: `ModBrandResTask` in
  `mod/mod-init.gradle`, templates in `mod/brand/` (README, "Name and icon"). `check-apk.py` looks for his name alone in
  both APKs and compares the pictures path by path. The jobs know this repository by its number, not by its name.
  Candidate files are called `GlucyMod-<version>-<our number>.apk`; the fixed-name copies for the download buttons
  got the new name two days later (2026-12-27, above).
- 2026-12-25 — merge of the author's 1.3.4-Alpha: the settings rows "Alert pause" and "Pump" are items of his new
  settings list; the always-on hook sits after his "nothing changed" check; the address of his repository is
  `ctqvva/Glucy` in our scripts and jobs; the watch build on Windows gets small SDK wrappers for his watch face script
  (it calls `apksigner`, Windows has only `apksigner.bat`); our watch also passes on his new journal complication refresh.
- 2026-12-04 — the front page for the release mod-1.3.3-33: the download buttons lead to the latest release
  (`releases/latest/download/` and the fixed-name copies), the version line names no version, so nothing on the
  front page is edited at a release any more.
- 2026-12-17 — the pump link journal: the app's version and process number at every start, and why the earlier processes
  ended (Android 11 and later).

## mod-1.3.3-33 — 2026-12-04 (based on JugglucoNG 1.3.3-Alpha; candidate 33 from `main` b20f43a2c, the same app code
as build 32 on the owner's phone and watch since 2026-12-03; not installed on the phone, by the owner's word: its own
files passed the phone and watch emulators)
For the user:
- 2026-12-03 — the watch face draws the phone's forecast line: the phone sends it with every new reading, the same
  line as on the phone's always-on display (meals, insulin, activity, the time-of-day profile and the adaptive
  forecast included), the whole horizon. The watch no longer computes its own line while these messages come; it
  does so again, as before, when the phone is silent for a while, has the notification chart's forecast off or is
  an older build. A line is drawn only when it starts from the reading the watch shows (the same time and value),
  never one of an older reading or another lane. The phone's active insulin comes with every reading too, so the
  face updates it each minute. The author's chart screen in the watch app keeps its own forecast.
  On the watch: when heart rate and steps collection is switched off, the whole queue goes to the phone, not only
  what fits in 20 s; the author's tile, if added, follows every reading again.
- 2026-12-03 — the watch uses less battery. While our watch face is on, the author's complications and tile are not
  asked to update on every reading (24 requests to the system a minute before; the tile, if added, at most once a
  minute; on another face the author's complications work as before). Heart rate and steps collection on the watch
  is off by default, also after an update: the switch "Collect heart rate and steps" on the watch's
  "JugglucoNGmod - health" page; off, the watch drops its Health Services subscription, sends what it had queued
  once and sends nothing more, so the phone's "JugglucoNGmod watch" screen keeps the last heart rate, steps and
  watch battery with their time. On, it works as before, but sends at most every 30 min and never asks for an early
  delivery on the phone's tick. Glucose, active insulin, alarms and the face's minute frame are unchanged.
- 2026-12-03 — the insulin left in the pump's reservoir on the phone's always-on display and the widget, on the
  active insulin line: "IOB 2.4 · Res 85" (whole units, rounded down); as fresh as the active insulin: up to 30 min
  after the pump's reading the number alone, up to 5 h with the reading's time, then nothing; no reservoir in the
  pump - no number. The watch face shows the short weekday ("Wed") under the date, smaller, in the dim mode too.
- 2026-12-02 — active insulin is computed by the phone itself, chosen by the "Active insulin" row of the "Pump"
  window: "As on the pump" (by default) - the pump's last number carried on between its readings by the pump's own
  curve, with the active insulin time set as on the pump (2:00–8:00 by 15 min, 5:00 by default; the setting says
  where it is on the pump) - or "By the app's insulin" - the author's computation from the app's journal (the row
  says when the journal is off: no number then). Pen doses from the journal are added on top; a journal dose that
  repeats a pump bolus (the same dose within 2 min of its delivery) is not counted twice. Without the pump link the
  number no longer freezes: it goes on for up to 5 h (after 30 min marked as old), then disappears - on the
  always-on display, the widget and the watch face; the home screen and the notification get it through the
  author's remote snapshot. Self-check: when the carried-on number misses the pump's by more than 0.2 U three times
  in a row, the pump's own number is shown as is with a hint to check the time; the time found from the pump's
  numbers is only a hint ("looks like X - check it on the pump").
- 2026-12-02 — the "Pump" window in the author's style: the setup screen "Setting up the pump" like the author's
  sensor wizards; "Permanent operation" as the author's master switch; the pump card like the author's sensor card
  (model and firmware as read, link state in colour, the numbers as a table, "Read" and "Pair again"; with "By the
  app's insulin" the pump's own active insulin with the app's number under it); the groups "Pump data" and
  "Warnings"; "Diagnostics" with the link journal and the key database as pages; the link probe section removed.

Build and checks:
- 2026-12-04 — `mod/publish-candidate.py --not-installed "..."`: the owner's word to publish a candidate that is not
  on the phone, only when its app code is the same as the build on the phone and its own files were checked on the
  emulators; the reason becomes a line of the public tag message. Without it the old gate stands: only the candidate
  marked installed is published.
- 2026-12-04 — each release also carries the phone and watch APKs under a name that is the same in every release
  (`JugglucoNGmod.apk`, `JugglucoNGmod-wear.apk`, byte for byte the versioned files), so the front page's download
  buttons can lead to the latest release without an edit: `mod/publish-candidate.py` uploads the copies, checks
  GitHub's digests of all 5 files and, after publishing, that `releases/latest/download/<name>` leads to the new
  release; `--verify` accepts an older release without the copies; the release text names them. The buttons'
  pictures are PNG now (the SVG stays as their source): some viewers do not show SVG pictures. The in-app update is
  unchanged (`update-manifest.json` names the versioned file).
- 2026-12-03 — unit tests for the complication-refresh slot (our face on or off, the tile's gap) and the heart rate
  freeze (off by default, the freeze once, nothing on a tick or a delivery, the 30-minute rule when on); the face
  reads its limits once a read and keeps its labels per locale; the phone's tick is one preferences write on the
  watch.
- 2026-12-03 — unit tests for the reservoir on the active insulin line and the weekday on the watch face.
- 2026-12-02 — unit tests for the active insulin (the pump's curve, the set time, the self-check, the memory file,
  the journal copies) and for the new "Pump" window.
- 2026-12-01 — the front page for the release mod-1.3.3-27: the download buttons and the version line point to it;
  in the table the pump and the phone's always-on display are "since 1.3.3-27" (the first release with them).

## mod-1.3.3-27 — 2026-12-01 (based on JugglucoNG 1.3.3-Alpha; candidate 27 from `main` a5ac154be, the same pump code
as build 26 on the owner's phone since 2026-12-01; checked on a phone)
For the user:
- 2026-12-01 — the pump link holds through short signal gaps: after every connection the app asks the pump to keep
  the link through up to 20 s without signal instead of 3 s (up to 10 s if it refuses); on one phone the link broke
  less often at night than before (a sign, not a proof). The "pump clock differs" warning no longer comes when the
  pump's clock is up to 5 min ahead of the phone (before, a lead of a few seconds was enough). After the pump comes
  back, the watchdog counts from the connection time: the first read comes about 10 min after the connection at the
  latest, where it could take up to 15 min before. The pump window's diagnostics have a "Link probe" section: the hint about the longer timeout and one
  switch "Signal level while the pump checks the phone" (off by default; journal lines for finding faults). The card
  "The phone erased the pairing" also names a slow check by the pump as a possible reason.
- 2026-11-29 — the phone's always-on display is brighter (the owner: our part of it was too dim): the number and the
  arrow pure white and bold, the small line in a heavier font, the greys, dots and lines lighter and a little
  thicker; the author's light sensor no longer dims the overlay (it went down to 30 % in the dark): Samsung's
  always-on screen already sets its own brightness by the light (one line in his file, hook `aod-bright`; his
  "Opacity" slider still dims it). The widget "JugglucoNGmod" shows the pump's active
  insulin as one more small line under the reading's age, by the always-on display's rule: "IOB 2.4", "IOB 0" at
  zero, the pump's reading time once older than 10 min, nothing past 30 min, without a pump or without a fresh
  glucose value; a line that does not fit the widget's width is left out, never cut; in the "number on top" layout
  the three small lines stay within the number's height, so the chart keeps its size.
- 2026-11-29 — the "Pump" window is laid out anew: a pump card on top (the link state, when the pump was read, active
  insulin, reservoir, battery and basal as tiles, faded while not connected); the pairing wizard as one card with
  "Step N of 4" (each warning with a title, the steps on the pump's menu as plates, the name to pick highlighted, the
  way back folded); "Permanent operation" as the main switch card; record warnings as amber notices, urgent ones red
  with the first sentence bold; the settings show only once the pump is paired or permanent operation is on; the link,
  key database, values and journal details in one folded "Diagnostics" row. The "Before you start" warning no longer
  names a pump model, firmware or phone. Our files only.
- 2026-11-27 — pump data over Bluetooth in place of the CareLink cloud. For the MiniMed 7xx pumps (740G, 770G, 780G;
  checked on one pump of the family, the others only by what other projects report): the phone reads the pump directly over
  Bluetooth, read only, without MiniMed Mobile, a cloud or a sign-in. The journal, the chart basal, the "IoB" chip,
  the watch face and Nightscout get the pump data. Not checked over Bluetooth yet: the marks of a bolus in progress,
  stopped early, square or dual wave; SmartGuard auto mode and filling the reservoir - their records may not reach
  the journal, or may come in as boluses. One "Pump" window (the settings row next to Nightscout,
  the app icon shortcut, a tap on the pump notifications): a pairing wizard (warnings, the steps on the pump, the
  pump's key database downloaded by itself or loaded from a file), the link state, the pump's reservoir in units,
  battery, active insulin and basal, "Permanent operation", the warning delay 20, 30 or 60 min, folded diagnostics.
  The CareLink cloud is removed: its sign-in, poll, window and "Sign in again" notification are gone, and for those
  who used it the cloud data stops coming after the update. What it left on the phone (the session, its key, the
  schedule, the cloud's alarm and work, the sign-in cookies) is removed by itself once, at the first start after the
  update; the pump journal, the pump state and the pump settings stay. The pump's hooks in the author's files: still two
  (`carelink-settings`, `carelink-tempbasal`), 4 changed lines as `mod/check-hooks.py` counts them (3 lines of ours,
  1 of theirs replaced).
  The pump is not called while another app's Bluetooth server sits in front of ours (Android 14 and newer) (it would
  hang there and Android would erase the pairing); the pump window and a notification say so, Bluetooth off and on or the other app leaving
  brings it back; an app known to do this is named when it is installed.
  Since 2026-11-28 (build 19) the warning is honest and urgent: not calling the pump does not keep it away (it may
  still connect through the phone's own system advertisements, and the phone then erases the pairing 30 s later), so
  a pop-up notification on its own "Pump: urgent" channel asks at once to turn Bluetooth off and on; the window says
  the same; the app checks every minute whether the other server is gone (was every 5 minutes).
- 2026-11-26 — the phone's always-on display ("Lock screen (AOD)", the author's accessibility overlay) in the look of
  the watch face's dim mode (`Common/src/main/java/tk/glucodata/mod/aod/`): the number centred (with the chart on, the
  author moves it towards the chart's last point, so it sat off to the right), the arrow to its right, the change and
  the reading's clock time small under it; below, 3 h of 5-minute dots (white in range, the author's zone colour
  outside it), dashed low and high lines with their values, thin hour lines with labels, the author's forecast as a
  thin dashed line. No background: no target band, no grid, no grey forecast fill. The number and the arrow are always
  white (the owner's choice). The author's service keeps when to show, the burn-in steps, the light sensor, the
  refresh and the position; of the author's AOD settings chart on/off and size, text size, arrow on/off, the delta
  interval, position and opacity still act, font, weight and "show delta" do not. One hook in the author's files, 2
  lines (`aod-block`, see HOOKS.md); if our block fails, the author's own drawing is shown. Samsung's always-on
  display (measured 2026-11-26) keeps the screen suspended and shows a redrawn window only when the
  system wakes it for about 2 s, every one to a few minutes - the author's look froze the same way; a window added
  anew it shows (xDrip+'s always-on display replaces its window every minute and kept changing on a test phone,
  2026-11-27). So while a Samsung phone's screen dozes the block takes the author's overlay window down and adds it
  again about once a minute (`mod/aod/ModAodWindow`), shows the time of the reading rather than its age, and skips a refresh that
  would draw the same picture. The pump's active insulin follows on the same line ("+0,9 · 17:01 · IOB 2,4"), from
  the author's remote snapshot slot (`ApiIobSnapshot`, the same number as on the watch face): "IOB 0" when there is
  none, nothing without a pump connection, the pump's reading time in brackets past 10 minutes, nothing past 30. On
  the owner's phone since 2026-11-26 (computer build 12); the tag comes with the next candidate from `main`.
- 2026-11-29 — watch face: the dim (always-on) screen's brightness is a setting on the watch, one share for the whole
  dim picture - 70, 80, 90 or 100 % of the normal colours, 90 % by default (it was 95 % for the number and the arrow,
  85 % for the rest); at 100 % the lines stay thinner and the number regular. The app entry "Graph hours" is now
  "Watch face" and holds both settings; a choice no longer closes it (swipe or back does). The face uses a new
  choice from its next dim frame. No hooks: our files only.

Build and checks:
- 2026-12-01 — the front page: two download buttons under the pictures, for the phone and for the watch, straight to
  the APK files of the latest release (`mod/screenshots/download-*.svg`); the links and the version line are in one
  block between `download-links` marks, changed on each release; the "Download" section is now "Install".
- 2026-12-01 — the front page (`.github/README.md`) is shorter: the main differences in four points, pictures of the
  watch face and the "Pump" window, the app icon with how to find it in the list of apps, the pump notes before
  pairing, the full table folded. The icon is cut from the emulator's list of apps. The pictures
  (`mod/screenshots/`) show made-up values only: the watch face is painted by `FaceReadmeShotsTest` (runs only with
  `MOD_README_SHOTS_DIR` set, otherwise skipped), the "Pump" window is a test build on the emulator with a made-up pump.
- 2026-11-27 — `mod/check-apk.py`: the phone manifest has none of the removed cloud's components
  (`CareLinkLoginActivity`, `CareLinkAlarmReceiver`, `CareLinkBootReceiver`) and the phone dex none of its strings
  (the cloud's discovery address, the old CareLink trial markers), in a test build and a candidate alike; upstream's
  boot receiver `NumAlarm` with `BOOT_COMPLETED` is there (after a reboot only it starts the process, and the pump
  starter arms the pump watchdog). `--self-test` runs these checks on made-up input. The CareLink trial is gone from
  the test build: only the made-up Bluetooth pump is left in `Common/src/modTrial/`.
- 2026-11-26 — a candidate reaches everyone only after the owner's "all ok" on the phone, as the very files checked
  there: `mod/publish-candidate.py mod-X.Y.Z-N --publish --checked "<what was checked>"` takes them from the owner's
  copy (`mod/apk-keep.py fetch`), checks them against the sha256 the candidate run printed in its log (GitHub keeps
  job logs 90 days, the artifact 14) and against our signature, uploads them into a draft, compares GitHub's own
  sha256 of each file, sets the annotated tag (its third line is the `--checked` text) and only then makes the
  release normal and Latest; afterwards it checks the release as an anonymous visitor. It publishes only the
  candidate the owner marked as the one on the phone (`mod/apk-keep.py installed`), built from `main` alone, newer
  than every release. `--probe` does the same into a draft under a probe tag and deletes it; `--verify` compares a
  published release with the copy. The `publish` job of `mod-build.yml` (it published right after the build;
  switched off since 2026-11-25) is removed.
- 2026-11-25 — `mod-sync.yml`, job `tests`: downloaded dependencies are cached between runs (Gradle modules, the
  wrapper, Robolectric's android-all images; no configuration cache, no build outputs, no secrets in that job), saved
  after red tests too. Their JVM command runs through `mod/jvm-tests.py`: a download failure (Maven 429, a plugin or
  an android-all image not fetched) runs it again, up to 3 attempts; up to 5 red classes of theirs, when nothing else
  failed, are run once more ("passed on retry" row in the report); our tests (`mod.*`) are never retried, and a test
  set (phone or watch) without our tests is red. Before, 11 of 59 runs were re-run by hand (17–24.11).

## mod-1.3.3-11 — 2026-11-24 (based on JugglucoNG 1.3.3-Alpha; candidate 11, the first GitHub release; the same
code as candidate 10, checked on a phone and a watch)
For the user:
- 2026-11-23 — CareLink for the MiniMed 7xx pumps: every 5 min (or 10, 15) the app takes the pump data from the
  Medtronic CareLink cloud (sent there by MiniMed Mobile). The journal gets the pump boluses and the carbs from the
  pump's bolus calculator, the chart the real basal (normal and temporary; a pump stop is a gap with a note), the
  "IoB" chip the pump's active insulin; the author's code sends the records to Nightscout. Own "CareLink" window from
  the settings: sign-in on the Medtronic page (the app does not see or keep the user name and password; the session
  is encrypted with an Android Keystore key and goes into no backup), reservoir, pump battery, active insulin, data
  age, "Update now", interval, warning delay. Notifications: sign in again, no pump data for N min, pump records not
  saved. Two hooks in the author's files, 3 lines (`carelink-settings`, `carelink-tempbasal`, see HOOKS.md). On a
  phone since 2026-11-18 (candidates 3 and 4, computer builds 6 and 8, candidates 9 and 10 with the 1.3.3-Alpha);
  the tag comes with the next candidate from `main`.
- 2026-11-23 — watch block for a Wear OS watch with JugglucoNGmod on the phone and the watch: own watch face
  "JugglucoNGmod" (whole circle; glucose, arrow, change over 5 min, age in seconds, 1/3/6 h chart with hour lines and
  the forecast, time, date, phone and watch battery, the pump's active insulin with CareLink; a reading on the face
  0–1 s after the phone; chart length in the "Graph hours" app entry; the author's face is "JugglucoNGmod classic");
  "Snooze alarm" app entry for a watch button (snoozes on the watch and the phone); the phone's alarm settings sent to
  the watch, on the watch vibration only, own watch alarm screen with large buttons; glucose missed while away from
  the phone filled in from the phone (up to 72 h); heart rate and steps from the watch (Health Services) on the
  phone's "JugglucoNGmod watch" screen. The author's files are not changed. On the owner's phone and watch since
  2026-11-18 (candidates 4 and 5, computer builds 6–8, candidates 9 and 10 with the 1.3.3-Alpha); the tag comes with
  the next candidate from `main`.
- 2026-11-18 — launcher icon of the phone and the watch: the author's icon with an orange "M" badge in the
  bottom-right corner, to tell JugglucoNGmod apart from the official JugglucoNG (`Common/src/mod/res/`: the author's
  foreground picture is layered under our badge, so a new author's icon comes through; the badge stays inside the
  round mask of the watch). On the owner's phone and watch since 2026-11-18 (candidates 4 to 10); the tag comes with
  the next candidate from `main`.

Build and checks:
- 2026-11-24 — GitHub releases are on (repository variable `MOD_PUBLISH_RELEASES`): a candidate of `main` alone
  becomes a normal, latest release with the phone APK, the watch APK and `update-manifest.json` for the in-app
  update, its tag set by the release; candidates with block branches stay on their run page only.
- 2026-11-23 — watch block JVM tests (about 480: shared code, watch, phone side); contract tests that turn red when
  the author changes code we copy (`ModAlarmContractTest`, `HistoryGapFillTest`), what to compare after a merge is in
  `mod/SYNC.md`. `mod/check-apk.py`: our watch components and permissions in the wear APK, both face names, our faint
  dot instead of the author's ongoing-activity icon; the watch APK carries our watch classes, never CareLink's or the
  watch block's phone side. `mod/mod-init.gradle`: Health Services for the watch `mod` build only.
- 2026-11-18 — CareLink JVM tests (231) on made-up cloud answers, no personal data: sign-in, parsing, journal and
  basal writers, poller, scheduler, the window model, a contract test of the `carelink-tempbasal` hook.
- 2026-11-16 — CareLink trial (`Common/src/modTrial/`): test builds `-mod0` carry a fake CareLink for emulator
  scenarios; `mod-build.yml` builds the phone once more like a candidate and checks the trial is not in it.
- 2026-11-16 — `mod/check-apk.py`: the phone APK has the CareLink components, the watch APK has none.
  `mod/check-secrets.sh`: pre-push patterns (JWT, e-mail, Windows home path, raw cloud folder).

## mod-1.3.3-10 — 2026-11-23 (based on JugglucoNG 1.3.3-Alpha; candidate 10, checked on a phone and a watch)
For the user:
- 2026-11-21 — home-screen widget "JugglucoNGmod" next to the author's two, in the xDrip look: transparent, the number
  in range color, trend arrow, change over 5 min, "N min ago", 3 h of dots where each dot is a 5-minute average; a
  stale reading is grey and struck through. One row of icons high by default, resizable. Its own settings window with
  a live preview, per widget, opened on placement and from the widget's "Settings"; an app-icon shortcut "Widget
  settings" while a widget is placed. The author's files are not changed. Checked on a phone with candidate 9 (on
  1.3.2-Alpha); merged into `main` after 1.3.3-Alpha, the tag comes with the first 1.3.3 candidate checked on a phone.
- 2026-11-17 — renamed to JugglucoNGmod (candidates 1-2 were built under the former name and package): app name
  "JugglucoNGmod" (watch face too), package `tk.glucodata.ng.mod` (installs as a new app), repository
  `lbarmen/JugglucoNGmod`; inside: folder `mod/`, build type `mod`, hook mark `MOD-HOOK`, tags `mod-X.Y.Z-N`. The
  versions below were built under the former name.
- 2026-11-17 — new signing key (certificate CN=JugglucoNGmod), fingerprint in `mod/mod-cert.sha256`. Builds
  signed with the former key (candidates 1 and 2) cannot be updated in place: install as a new app.
- 2026-11-16 — the author's code is exactly his JugglucoNG 1.3.2-Alpha release: 47 of his unreleased changes (alarms,
  Nightscout, watch) that were in candidate 2 are removed; they will return with his next release.

Build and checks:
- 2026-11-16 — `main` rebuilt once on the 1.3.2-Alpha release (6d8bb06f6): our commits are carried over on top, our
  files did not change, commit messages have no service marks. The former history (and the sources of candidate 2) is
  kept on the owner's computer.
- 2026-11-16 — `mod-sync.yml`: the author's test that is not yet in his code of the checked version is skipped with a
  note in the table instead of turning the check red (`tools/test-nightscout-backlog.py` appeared after 1.3.2-Alpha).
- 2026-11-16 — `mod/check-hooks.py`: every change in an author's file must be within 3 lines of a `MOD-HOOK` mark; a
  deleted author's file, a new file outside our paths, a binary file, a file mode change - red. Instead of "0 changes
  in the author's files", `check-apk.py` runs this check: the first hook will not turn every build red.
- 2026-11-15 — personal deny list for `mod/check-secrets.sh` (own Nightscout address, serial numbers): a file outside
  the repository, read only by the check on the owner's computer, values are not shown; entries are added with
  `mod/secrets-deny.py`. It also checks the texts of our commits and binary files; what is found by the general
  patterns is also printed masked.
- 2026-11-15 — the candidate number N is higher not only than the tags but than all earlier candidates of the same
  version (built and unfinished) and does not repeat when a build is restarted: otherwise two different APKs would
  have one version (`mod/candidate-number.sh`, checked also before the build with the key). `mod/apk-keep.py` finds
  candidates by their files on the build page and reports a repeated number as FAIL.
- 2026-11-15 — `mod/apk-keep.py`: the 5 latest candidate APKs on the owner's computer (downloads, checks the
  signature, version code and hashes).
- 2026-11-15 — tools for merging JugglucoNG updates: lists `mod/our-paths.txt` and `mod/risk-areas.txt`, a report on
  the author's new code (`mod/sync-report.py`), a hook check and a budget of changes in the author's files - at most
  15 files and 60 lines (`mod/check-hooks.py`), a secrets check only in our commits (`check-secrets.sh --ours`).
- 2026-11-15 — golden runs: 13 synthetic glucose series through the author's alarm and forecast code
  (`Common/src/testMobile/java/mod/`, expected decisions in `mod/golden/`).
- 2026-11-15 — daily check of the latest JugglucoNG release (`.github/workflows/mod-sync.yml`): merge inside the job,
  report, hooks, budget, secrets, build, the author's tests and our golden runs; no secrets, sends nothing.
- 2026-11-15 — repository front page `.github/README.md` with the table of differences (the author's README is not
  touched); this list is split by version.
- 2026-11-15 — merging a release through the PR `sync/<release>` (`mod/sync-merge.sh`, procedure in `mod/SYNC.md`, log
  in `mod/SYNC-LOG.md`), a Juggluco summary once a month (`mod/juggluco-summary.py`); a candidate for the phone only
  when the author's code in `main` is exactly his release older than 7 days; a reminder about blocks on test for
  longer than 7 days (`mod-remind.yml`); `main` is protected by a ruleset (`mod/ruleset-main.json`).
- 2026-11-15 — a light check of a PR made only of our `.md` files (except `mod/HOOKS.md` and `Common/`): hooks,
  budget and secrets - yes, build and tests - no, about a minute; a test build is not started for such branches.
- 2026-11-15 — fixes after the critics' review: a crashed hook or secrets check script no longer gives a green
  `report`; the build with the key takes exactly the block commits that the pre-check saw; the age of their release
  is also counted from the commit (a moved tag); the secrets check is wider (passwords without `=`, conflict
  resolutions); `sync-merge.sh`: `continue` after fixes, `finish` checks `report` and switches off the author's new
  jobs before and after the merge; reminders are more honest (red check, GitHub unavailable).
- 2026-11-15 — `mod/SYNC.md`: what to do in every red case (before and after sending the PR), `continue`, golden
  runs to the end, the Juggluco summary command for Windows.

## Candidate 2 — 2026-11-15 (based on JugglucoNG 1.3.2-Alpha and 47 of his unreleased changes from 14.11)
The first version with a tag. Candidate 1 did not get the tag: the watch face crashed on the watch (the second error
below).

For the user:
- 2026-11-14 — build type `mod`: package `tk.glucodata.ng.mod`, name "JugglucoNGmod" in 16 languages, an icon with
  another background, watch face "JugglucoNGmod", own version code (103201, watch 1103201), updates from this
  repository, the fallback update source is switched off.
- 2026-11-14 — watch face: in the official 1.3.2 it crashes with "String resource ID #0x0" - the names and icons of
  the colors get into the code as 0 and are thrown out by shrinking. The watch is built with real resource numbers
  and the former way of resource shrinking (`mod/gradlew-mod.sh`: `-Pandroid.nonFinalResIds=false`,
  `-Pandroid.r8.optimizedResourceShrinking=false`); the resources themselves are kept just in case by
  `Common/src/wearMod/res/raw/mod_keep.xml`.
- 2026-11-15 — watch face, the second error ("#0x0" on the watch after the fix): the `complication_*_style.xml` colors
  are created by the class name `ComplicationDrawable`, and the former way of resource shrinking does not keep its
  constructor - black screen, `NoSuchMethodException`. Our own rule `mod/proguard-mod.pro` and a check of constructors
  in the build. Checked on a watch on 15.11.2026.

Build and checks:
- 2026-11-14 — build and APK checks in GitHub Actions (`mod-build.yml`, `mod/check-apk.py`), a secrets check before
  a commit (`mod/check-secrets.sh`).
- 2026-11-15 — candidate build: `main` + block branches, signed with our own key (environment `mod-signing` with
  manual confirmation, `main` only), a check that "the branches bring no new code of the author", the certificate
  fingerprint is compared with `mod/mod-cert.sha256`, `update-manifest.json` (`mod/make-update-manifest.py`). APKs are
  on the build page; GitHub releases are not made yet (the `publish` job is switched off by the variable
  `MOD_PUBLISH_RELEASES`).
