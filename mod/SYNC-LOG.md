# Log of Glucy (JugglucoNG until 1.3.4) merges (mod/sync-merge.sh)

| date | their release | version | commits | conflicts | risk flags | decision | review, min |
|---|---|---|---|---|---|---|---|
| 2026-11-21 | 1.3.3-Alpha | 1.3.3-Alpha | 272 | 0 (by hand) | sensor 1, alarms 11, forecast 5, journal and database 2, Nightscout 7, watch 10, build 9, native code 13, sensor (driver dependency) 6 | merge: 0 conflicts, no hooks touched; red 19.11 = their new Spanish locale with app_name JugglucoNG (fixed: our values-es in mod and wearMod, check-apk now checks watch_face_name too); red 20.11 = Maven repositories unreachable from the runner (not the code) | 25 |
| 2026-12-25 | 1.3.4-Alpha | 1.3.4-Alpha | 1092 | 2 (by hand) | sensor 20, alarms 11, forecast 14, journal and database 23, Nightscout 14, watch 97, build 33, native code 172, permissions 3, sensor (driver dependency) 19 | merge: owner approved the GlucyMod plan part 2 on 25.12 (take 1.3.4-Alpha); six places by hand, fixes A, B, C and critic fixes on this branch; local tests (known Windows reds only), phone and watch emulators green | 45 |
