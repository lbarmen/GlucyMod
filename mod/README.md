# GlucyMod

**Unofficial build of [Glucy](https://github.com/ctqvva/Glucy), formerly JugglucoNG.** It is not made by the author of
Glucy. Do not report problems of GlucyMod to the Glucy or Juggluco authors, write them in
[Issues](https://github.com/lbarmen/GlucyMod/issues) of this repository.

The author renamed his app in 1.3.4-Alpha; this build was called JugglucoNGmod up to mod-1.3.3-33. The names nobody sees
stay: the package `tk.glucodata.ng.mod`, the signing key, the `mod` build type, the tags `mod-…`; the comments in our
sources may still say JugglucoNGmod.

This page is about the build and the structure. What it is and how it differs from the official app is on the
[front page](/.github/README.md), changes by version are in [CHANGES.md](CHANGES.md).

**Not a medical device.** The app is not certified. Readings and alarms may be wrong or may not arrive.
Base treatment decisions on your own glucose meter and on your doctor's advice. Use at your own risk (GPL-3.0,
sections 15–16).

## What it is
The same Glucy for an Android phone and a Wear OS watch, plus a few changes of our own. The author's code is not
rewritten: everything of ours lives in our own files, so that Glucy updates can be merged easily.

There is one table of differences from the official app, on the [front page](/.github/README.md): a new difference is
added there.

## Versions
- A version is a tag `mod-<Glucy version>-<our number>` on `main`, for example `mod-1.3.4-51`; it is set after a
  check on a phone or a watch.
- The version code in the APK is theirs × 100 + our number (1.3.4 → 103401, 103402…), for the watch + 1 000 000.
- Own signature, the certificate fingerprint is [mod-cert.sha256](mod-cert.sha256). In-app updates look at the
  releases of this repository. A candidate becomes a release only after a check on the owner's phone, with the
  very files of its build run (`mod/publish-candidate.py`, no rebuild).
- The text of a release is `mod/release-notes.md`, the build puts the names and hashes in. Its parts "Before you update"
  and "What is new" are written anew for every release, before the candidate is built.

## Libraries taken from the author's APK
Since his 1.3.4 the author replaced the closed-source vendor libraries (Libre 3, CareSens Air, calibration) with open
code: what is left are 2 files, `libc++_shared.so` for arm64-v8a and armeabi-v7a (the C++ runtime, ≈ 1.5 MB; 13
files in 1.3.3). As with the author, they are not in git: the build downloads his published APK
[1.2.3-Alpha](https://github.com/ctqvva/Glucy/releases/tag/1.2.3-Alpha), checks its hash and takes only the needed
files out of it (`scripts/restore-build-inputs.sh`, the list and hashes are in `scripts/dist/build-inputs.json`).
Details: `docs/distribution.md`, section "Private JNI inputs" (the author's text, its counts are older). The Sibionics
driver is written in Kotlin, and the author's build does not put vendor libraries next to it.

## Name and icon
Nothing in the author's files is edited for our name. At build time `ModBrandResTask` (`mod/mod-init.gradle`) reads his
resources and adds a stronger layer to ours: each of his texts with the word Glucy once more with GlucyMod, in every
language, and four of his pictures (the icon, the one-colour icon, the lettering for light and dark) with our "M" and
"Mod" drawn in. The templates of the pictures are in `mod/brand/`: a whole picture of ours with a line
`<!-- theirs WxH -->` where the inside of his goes. A new text of his and a new look of these four pictures come through
by themselves; when a picture is gone or has another size, the build stops and says which one. `mod/check-apk.py` looks
for his name alone in the built APKs. Neither sees a name typed right in the code or a new picture under another name:
that is a line in [SYNC.md](SYNC.md). Texts we say in our own way are in `Common/src/mod/res` and
`Common/src/wearMod/res`.

## Build
Only through our own wrapper - it attaches the `mod` build type (`mod/mod-init.gradle`), the author's files are not
changed:

    bash mod/gradlew-mod.sh :Common:assembleMobileMod
    bash mod/gradlew-mod.sh :Common:assembleWearMod

The phone and the watch are built in separate runs: the watch needs a parameter for the watch face, the wrapper adds it
by itself.

The build and APK checks are the GitHub Actions job `.github/workflows/mod-build.yml`, the checks are
`mod/check-apk.py`. Before every commit - `bash mod/check-secrets.sh`. Hooks into the author's files are in
[HOOKS.md](HOOKS.md).
The check knows the owner's own Nightscout address and serial numbers from a personal list - a file outside the
repository, `../secrets-deny.txt`; only the check on the owner's computer reads it, it is not there in GitHub Actions.
Entries are added with `python -X utf8 mod/secrets-deny.py add` (the value is shown neither when typed nor in the
report).

Merging Glucy releases: every morning `.github/workflows/mod-sync.yml` checks their latest release (merge inside
the job, report, build, their tests, our golden alarm runs); the merge itself is done by a chat through the PR
`sync/<release>` - [SYNC.md](SYNC.md). Into `main` - only through a PR with a green `report` check (the ruleset
`mod/ruleset-main.json`). A PR made only of our `.md` files (except `mod/HOOKS.md` and files in `Common/`) is checked
without a build and tests, in about a minute.

## Credits and license
- [Glucy](https://github.com/ctqvva/Glucy), formerly JugglucoNG — [ctqvva](https://github.com/ctqvva) and contributors.
- [Juggluco](https://github.com/j-kaltes/Juggluco) — Jaap Korthals Altes; Glucy grew out of it.
- Thanks to them for the open code.

License: GPL-3.0, as the original ([LICENSE.txt](../LICENSE.txt)). The sources of each release are the tag `mod-…`
in this repository.
