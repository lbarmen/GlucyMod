**Unofficial build of Glucy, formerly JugglucoNG** (based on Glucy @UPSTREAM@). Not a medical device: base treatment
decisions on a glucose meter and a doctor. What is changed — [mod/CHANGES.md](https://github.com/lbarmen/GlucyMod/blob/@SHA@/mod/CHANGES.md),
details — [mod/README.md](https://github.com/lbarmen/GlucyMod/blob/@SHA@/mod/README.md).

- `@PHONE@` — phone (package `tk.glucodata.ng.mod`, installs next to the official Glucy and over JugglucoNGmod, the
  name of this build up to 1.3.3-33: the data and the settings stay).
- `@WEAR@` — Wear OS watch (install as a file or via adb, not from a store).
- `JugglucoNGmod.apk`, `JugglucoNGmod-wear.apk` — the same two files under a name that stays the same in every
  release: the download buttons on the front page lead to them.
- `update-manifest.json` — for the in-app update.

Signature (SHA-256 of the certificate): `@CERT@`. Built in GitHub Actions from commit `@SHA@`.
