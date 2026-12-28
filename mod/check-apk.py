#!/usr/bin/env python3
"""GlucyMod: checks on built `mod` APKs. Every check prints OK or FAIL; any FAIL -> exit 1.

Run from the repository root after `bash mod/gradlew-mod.sh ... assembleMobileMod assembleWearMod`:
  python3 mod/check-apk.py --phone PATH --wear PATH --release N --mode test|release [--no-vendor]

--mode test     signature must differ from both upstream keys (one-time key of the run)
--mode release  additionally the signature must equal mod/mod-cert.sha256
--no-vendor     skip the vendor library check (emulator x86_64 build has no vendor libraries)
--manifest P    update-manifest.json must describe the phone APK (required with --mode release)

  python3 mod/check-apk.py --trial-absent PHONE_APK
                only: a phone APK built with -PmodRelease=N (N >= 1) has no made-up Bluetooth pump (marker
                strings, the pump's class descriptor)

  python3 mod/check-apk.py --self-test
                only: the manifest and dex checks of the removed CareLink cloud and the check of our name in the
                texts on made-up input (no APK, no build tools) - each must fail on what was left and pass without it
"""
import argparse
import fnmatch
import glob
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile

PACKAGE = 'tk.glucodata.ng.mod'
APP_NAME = 'GlucyMod'
# Our own watch face (watch block, part 3b) carries this name; upstream's face keeps theirs as a spare.
MOD_WATCHFACE_NAME = 'GlucyMod'
# Upstream's name in the texts of an APK of ours: only their notice about their own new name (our builds never show it;
# the same two as MOD_BRAND_KEEP in mod/mod-init.gradle) and our line under the name in Settings, "Based on Glucy (...)".
THEIR_NAME = re.compile(r'(?<!ctqvva/)Glucy(?!Mod)')  # the address of their repository is not a name
THEIR_NAME_KEPT = {'glucy_rename_title', 'glucy_rename_body', 'glucy_former_name'}
BASED_ON = 'Glucy (JugglucoNG)'
# Our components that must be in the wear APK (declared in Common/src/wearMod/AndroidManifest.xml).
MOD_WEAR_COMPONENTS = ['tk.glucodata.mod.watch.SnoozeButtonActivity', 'tk.glucodata.mod.watch.ModWearListener',
                       'tk.glucodata.mod.watch.face.ModWatchFaceService',
                       'tk.glucodata.mod.watch.face.FaceSettingsActivity',
                       # heart rate and steps (watch part 4b)
                       'tk.glucodata.mod.health.HealthActivity', 'tk.glucodata.mod.health.hs.ModHealthListenerService',
                       'tk.glucodata.mod.health.hs.ModHealthStarter', 'tk.glucodata.mod.health.hs.ModHealthBootReceiver',
                       # our alarm screen and its starter (watch part 8)
                       'tk.glucodata.mod.watch.alarm.ModAlarmActivity', 'tk.glucodata.mod.watch.alarm.ModAlarmStarter']
# Permissions the phone APK must not request: nobody asks for them, a library upstream's app uses implies them; our phone
# manifest removes them.
MOD_PHONE_NOT_ASKED = ['android.permission.READ_PHONE_STATE', 'android.permission.READ_EXTERNAL_STORAGE',
                       'android.permission.WRITE_EXTERNAL_STORAGE']
# Permissions the wear APK must request, exact names (watch part 4b; upstream's watch manifest has
# 'BODY_SENSORS_BACKGROUND ' with a trailing space, which no system knows).
MOD_WEAR_PERMISSIONS = ['android.permission.BODY_SENSORS', 'android.permission.BODY_SENSORS_BACKGROUND',
                        'android.permission.health.READ_HEART_RATE',
                        'android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND',
                        'android.permission.ACTIVITY_RECOGNITION', 'android.permission.RECEIVE_BOOT_COMPLETED']
# Upstream's watch minSdk: Health Services (minSdk 30) is overridden in our manifest, never raises it.
UPSTREAM_WEAR_MIN_SDK = '26'
# Our phone components of the watch block (declared in Common/src/mobileMod/AndroidManifest.xml, watch parts 1, 2, 5).
MOD_PHONE_COMPONENTS = ['tk.glucodata.mod.watch.ModPhoneListener', 'tk.glucodata.mod.watch.ModWatchStarter',
                        'tk.glucodata.mod.watch.ModWatchActivity']
# Must match packagingOptions.jniLibs.excludes in upstream Common/build.gradle.
VENDOR_EXCLUDES = ['libdata-handle-lib*.so', 'libnative-algorithm-*.so', 'libnative-algorithm-jni-*.so',
                   'libnative-encrypy-decrypt-v110.so', 'libnative-sensitivity-v110.so', 'libnative-struct2json.so']

failures = []


def ok(msg):
    print(f'OK    {msg}')


def fail(msg):
    print(f'FAIL  {msg}')
    failures.append(msg)


def check(cond, msg):
    (ok if cond else fail)(msg)
    return cond


def run(cmd):
    # errors='replace': dexdump prints raw bytes of dex strings, not always valid UTF-8
    return subprocess.run(cmd, check=True, capture_output=True, text=True, encoding='utf-8', errors='replace').stdout


def build_tool(name):
    home = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    found = sorted(glob.glob(os.path.join(home, 'build-tools', '*', name)))
    if not found:
        sys.exit(f'{name} not found under {home}/build-tools')
    return found[-1]


def badging(apk):
    out = run([build_tool('aapt2'), 'dump', 'badging', apk])
    m = re.search(r"package: name='([^']*)' versionCode='([^']*)' versionName='([^']*)'", out)
    labels = dict(re.findall(r"^application-label(-[^:]*)?:'([^']*)'", out, re.M))
    return m.group(1), int(m.group(2)), m.group(3), labels


def norm_hex(s):
    return re.sub(r'[^0-9a-f]', '', s.lower())


def apk_cert(apk):
    out = run([build_tool('apksigner'), 'verify', '--print-certs', apk])
    certs = re.findall(r'certificate SHA-256 digest: ([0-9a-fA-F]+)', out)
    return {norm_hex(c) for c in certs}


def upstream_certs():
    certs = {}
    certs['upstream production (scripts/dist/production-cert.sha256)'] = norm_hex(
        open('scripts/dist/production-cert.sha256').read())
    out = run(['keytool', '-list', '-v', '-keystore', 'Common/everyone.keystore',
               '-storepass', 'IDontKnow', '-alias', 'thealias'])
    m = re.search(r'SHA256:\s*([0-9A-F:]+)', out)
    certs['upstream everyone.keystore'] = norm_hex(m.group(1))
    return certs


def build_gradle_value(name):
    text = open('Common/build.gradle', encoding='utf-8').read()
    m = re.search(rf"^\s*{name}\s*=\s*'?([^'\s]+)'?", text, re.M)
    return m.group(1)


def buildconfig_version_code(variant_dir):
    """VERSION_CODE from the generated BuildConfig: .java source, or compiled .class / .jar (AGP may emit bytecode)."""
    rx = re.compile(r'VERSION_CODE\s*=\s*(\d+)')
    for f in glob.glob(f'Common/build/generated/**/{variant_dir}/**/BuildConfig.java', recursive=True):
        m = rx.search(open(f, encoding='utf-8').read())
        if m:
            print(f'      BuildConfig: {f}')
            return int(m.group(1))
    targets = glob.glob(f'Common/build/intermediates/**/{variant_dir}/**/tk/glucodata/BuildConfig.class', recursive=True)
    for jar in glob.glob(f'Common/build/intermediates/**/{variant_dir}/**/*.jar', recursive=True):
        try:
            with zipfile.ZipFile(jar) as z:
                if 'tk/glucodata/BuildConfig.class' in z.namelist():
                    targets.append(jar)
        except zipfile.BadZipFile:
            pass
    for t in targets:
        cmd = ['javap', '-constants', '-cp', t, 'tk.glucodata.BuildConfig'] if t.endswith('.jar') \
            else ['javap', '-constants', t]
        m = rx.search(run(cmd))
        if m:
            print(f'      BuildConfig: {t}')
            return int(m.group(1))
    found = [f for f in glob.glob('Common/build/**/BuildConfig*', recursive=True) if variant_dir in f]
    print(f'      BuildConfig not found for {variant_dir}; candidates: {found[:10]}')
    return None


def resource_blocks(dump):
    """(id, 'type/name', its lines) of every resource in an `aapt2 dump resources` text."""
    blocks = []
    for line in dump.splitlines():
        m = re.match(r'\s+resource (0x[0-9a-f]+) (\S+)', line)
        if m:
            blocks.append((m.group(1), m.group(2), []))
        elif blocks:
            blocks[-1][2].append(line)
    return blocks


def brand_texts(blocks):
    """How many texts say our name, and the ones that still say upstream's."""
    named, left = 0, []
    for _, name, lines in blocks:
        named += sum(APP_NAME in line for line in lines)
        if name.split('/')[-1] not in THEIR_NAME_KEPT:
            left += [f'{name} {line.strip()[:70]}' for line in lines if THEIR_NAME.search(line)]
    return named, left


def picture_paths(text):
    """The paths of a vector: of its source, or of `aapt2 dump xmltree`. One written over several lines comes out of the
    build in one; one given by reference is a number there and cannot be compared."""
    text = re.sub(r'<!--.*?-->', '', text, flags=re.S)
    paths = re.findall(r'(?:android:pathData|pathData\([^)]*\))="([^"]*)"', text)
    return {' '.join(p.split()) for p in paths if not p.startswith('@')}


def read(path):
    with open(path, encoding='utf-8') as f:
        return f.read()


def check_brand(apk, kind):
    """ModBrandResTask (mod/mod-init.gradle) did its work in the built APK: our name in upstream's texts, in every
    language; our mark on their pictures - each path of theirs and of our template (mod/brand/) is in the APK's picture -
    and the launcher icon is made of those pictures."""
    blocks = resource_blocks(run([build_tool('aapt2'), 'dump', 'resources', apk]))
    named, left = brand_texts(blocks)
    check(named >= 300 and not left, f'{kind}: "{APP_NAME}" in {named} texts, "Glucy" alone in none'
          + (f' (left: {left[:5]})' if left else ''))
    based = [line.strip() for _, name, lines in blocks if name == 'string/glucy_former_name' for line in lines]
    foreign = [line for line in based if BASED_ON not in line]
    check(not foreign and (based or kind != 'phone'), f'{kind}: "Based on {BASED_ON}" in {len(based)} languages'
          + (f' (other: {foreign[:5]})' if foreign else ''))

    def tree(name):
        files = re.findall(r'\(file\) (\S+) type=XML', '\n'.join(found[name][1])) if name in found else []
        return run([build_tool('aapt2'), 'dump', 'xmltree', '--file', files[0], apk]) if len(files) == 1 else ''

    found = {name: (i, lines) for i, name, lines in blocks}
    flavor = 'mobile' if kind == 'phone' else 'wear'
    templates = sorted(glob.glob('mod/brand/*.xml' if kind == 'phone' else 'mod/brand/ic_launcher_*.xml'))
    for template in templates:
        name = os.path.basename(template)
        theirs = [f for f in (f'Common/src/{src}/res/drawable/{name}' for src in ('main', flavor)) if os.path.isfile(f)]
        want = picture_paths(read(template)).union(*(picture_paths(read(f)) for f in theirs))
        missing = want - picture_paths(tree(f'drawable/{name[:-4]}'))
        check(len(theirs) == 1 and not missing, f'{kind}: {name[:-4]} is upstream\'s picture with our mark ({len(want)} paths)'
              + (f' (missing: {len(missing)})' if missing else '') + ('' if len(theirs) == 1 else f' (theirs: {theirs})'))
    check(len(templates) >= 2, f'{kind}: {len(templates)} picture templates in mod/brand')
    for icon in [n for n in ('mipmap/ic_launcher', 'mipmap/ic_launcher_round') if n == 'mipmap/ic_launcher' or n in found]:
        layers = dict(re.findall(r'E: (background|foreground|monochrome)\b.*\n\s*A: \S+:drawable\([^)]*\)=@(0x[0-9a-f]+)', tree(icon)))
        wrong = [layer for layer in ('foreground', 'monochrome')
                 if not layers.get(layer) or layers[layer] != found.get(f'drawable/ic_launcher_{layer}', ('', []))[0]]
        check(not wrong, f'{kind}: {icon} shows these pictures' + (f' (not in: {wrong})' if wrong else ''))


def check_native():
    files = glob.glob('Common/.cxx/**/compile_commands.json', recursive=True)
    if not check(bool(files), f'compile_commands.json found ({len(files)})'):
        return
    for f in files:
        t = open(f, encoding='utf-8').read()
        check('-DAPPSUFFIX' in t and 'quotes(.mod)' in t and '-DRELEASEDIR=1' in t,
              f'native flags -DAPPSUFFIX=.mod and -DRELEASEDIR=1 in {f}')


def check_vendor(apk):
    inputs = json.load(open('scripts/dist/build-inputs.json'))['files']
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        bad = []
        expected = 0
        for item in inputs:
            parts = item['path'].split('/')
            abi, lib = parts[-2], parts[-1]
            entry = f'lib/{abi}/{lib}'
            excluded = any(fnmatch.fnmatch(lib, pat) for pat in VENDOR_EXCLUDES)
            if excluded:
                if entry in names:
                    bad.append(f'{entry} should be excluded')
                continue
            expected += 1
            if entry not in names:
                bad.append(f'{entry} missing')
            elif hashlib.sha256(z.read(entry)).hexdigest() != item['sha256']:
                bad.append(f'{entry} sha256 differs')
    check(not bad, f'vendor libraries in phone APK: {expected} expected, hashes = scripts/dist/build-inputs.json'
          + (f' — {bad}' if bad else ''))


def upstream_watchface_name():
    """Upstream's face name as our watch app shows it: renamed by our Common/src/wearMod/res/values/strings.xml to
    "GlucyMod classic" (watch part 3c2), so the face list tells it from ours and from the official app's."""
    m = re.search(r'name="watch_face_name"[^>]*>([^<]*)<',
                  open('Common/src/wearMod/res/values/strings.xml', encoding='utf-8').read())
    return m.group(1) if m else None


def check_resource_string(dump, name, want, what):
    m = re.search(rf'string/{re.escape(name)}\b.*?\n\s*\(\)\s*"([^"]*)"', dump, re.S)
    check(m and m.group(1) == want, f'{what} "{want}" in wear APK'
          + ('' if m else ' (not found)') + (f' (got "{m.group(1)}")' if m and m.group(1) != want else ''))


def check_watchface_name(apk):
    out = run([build_tool('aapt2'), 'dump', 'resources', apk])
    check_resource_string(out, 'watch_face_name', upstream_watchface_name(), "upstream's watch face name")
    check_resource_string(out, 'mod_watch_face_name', MOD_WATCHFACE_NAME, 'our watch face name')
    # in every language: a new one of upstream's must not leave two faces of one name in the watch's list
    own = {}
    for f in glob.glob('Common/src/wearMod/res/values*/strings.xml'):
        m = re.search(r'name="watch_face_name"[^>]*>([^<]*)<', open(f, encoding='utf-8').read())
        if m:
            own[os.path.basename(os.path.dirname(f)).partition('-')[2]] = m.group(1)
    m = re.search(r'string/watch_face_name\b[^\n]*\n((?:\s+\(.*\n)+)', out)
    names = dict(re.findall(r'\(([^)]*)\)\s*"([^"]*)"', m.group(1))) if m else {}
    bad = {language or 'default': name for language, name in names.items()
           if name != own.get(language, own.get(language.partition('-')[0], own.get('')))}
    check(bool(names) and not bad, f"upstream's watch face is told from ours in all {len(names)} languages of the wear APK"
          + (f' - {bad}' if bad else ''))


def novalue_fill_colors(apk):
    """The fill colours of the vector `drawable/novalue` in [apk] (its anydpi file; paths may be shortened)."""
    out = run([build_tool('aapt2'), 'dump', 'resources', apk])
    m = re.search(r'drawable/novalue\n((?:\s+\(.*\n)+)', out)
    files = re.findall(r'\(anydpi[^)]*\) \(file\) (\S+) type=XML', m.group(1)) if m else []
    if not files:
        return None
    tree = run([build_tool('aapt2'), 'dump', 'xmltree', '--file', files[0], apk])
    return set(c.lower() for c in re.findall(r'fillColor\([^)]*\)=(#[0-9a-fA-F]+)', tree))


def check_novalue(wear, phone):
    """Watch part 7c: the icon of upstream's ongoing activity, drawn by Wear OS at the bottom of every face, is our
    faint dot in the wear APK (Common/src/wearMod/res/drawable-anydpi-v24/novalue.xml overrides theirs); the phone
    keeps upstream's."""
    ours = set(c.lower() for c in re.findall(r'android:fillColor="(#[0-9A-Fa-f]+)"',
               open('Common/src/wearMod/res/drawable-anydpi-v24/novalue.xml', encoding='utf-8').read()))
    in_wear = novalue_fill_colors(wear)
    check(in_wear == ours, f'wear APK: novalue is our faint dot {sorted(ours)}' + ('' if in_wear == ours else f' (got {in_wear})'))
    in_phone = novalue_fill_colors(phone)
    check(in_phone is not None and in_phone != ours, "phone APK: novalue is upstream's" + (f' (got {in_phone})' if in_phone == ours or in_phone is None else ''))


def check_wear_components(apk):
    """Our watch components are in the wear APK's manifest; our face is a wallpaper service without an editor action
    (upstream's WATCH_FACE_EDITOR would open their WatchFaceConfigActivity, any other value hides the face), and our
    editor is an app entry of its own ("Watch face", "Graph hours" until 2026-11-29)."""
    out = run([build_tool('aapt2'), 'dump', 'xmltree', '--file', 'AndroidManifest.xml', apk])
    names = set(re.findall(r'A: (?:http://schemas.android.com/apk/res/android:)?name\([^)]*\)="([^"]+)"', out))
    missing = [c for c in MOD_WEAR_COMPONENTS if c not in names]
    check(not missing, f'wear APK declares our {len(MOD_WEAR_COMPONENTS)} components'
          + (f' (missing: {missing})' if missing else ''))
    block = editor = ''
    for m in re.finditer(r'E: (?:service|activity)\b(?:(?!\n\s*E: (?:service|activity|receiver|provider)\b)[\s\S])*',
                         out):
        if 'tk.glucodata.mod.watch.face.ModWatchFaceService' in m.group(0):
            block = m.group(0)
        if 'tk.glucodata.mod.watch.face.FaceSettingsActivity' in m.group(0):
            editor = m.group(0)
    check('android.permission.BIND_WALLPAPER' in block and 'android.service.wallpaper.WallpaperService' in block
          and 'wearableConfigurationAction' not in block,
          'our watch face: BIND_WALLPAPER, wallpaper service filter, no editor action (Wear OS leaves a face with an '
          'action other than WATCH_FACE_EDITOR out of the picker - watch, 18.11.2026)')
    check('WEARABLE_CONFIGURATION' not in editor and 'WATCH_FACE_EDITOR' not in editor,
          'our watch face editor: not a face editor by action (no WEARABLE_CONFIGURATION, no WATCH_FACE_EDITOR)')
    check('android.intent.action.MAIN' in editor and 'android.intent.category.LAUNCHER' in editor,
          'our watch face editor: own launcher entry "Watch face" (watch part 3c2)')
    check_wear_alarm(apk, out)
    check_wear_health(apk, out)


def check_wear_alarm(apk, xmltree):
    """Our alarm screen (watch part 8): private, over the lock screen, turns the screen on, one instance - as
    upstream's; its starter private."""
    blocks = component_blocks(xmltree)
    screen = blocks.get('tk.glucodata.mod.watch.alarm.ModAlarmActivity', '')
    false = r'=(?:false|\(type 0x12\)0x0)\b'
    true = r'=(?:true|\(type 0x12\)0xffffffff)\b'
    check(re.search(r'exported\([^)]*\)' + false, screen) is not None
          and re.search(r'showWhenLocked\([^)]*\)' + true, screen) is not None
          and re.search(r'turnScreenOn\([^)]*\)' + true, screen) is not None
          and re.search(r'launchMode\([^)]*\)=(?:2|\(type 0x10\)0x2|singleTask)\b', screen) is not None,
          'our alarm screen: not exported, showWhenLocked, turnScreenOn, singleTask')
    starter = blocks.get('tk.glucodata.mod.watch.alarm.ModAlarmStarter', '')
    check(re.search(r'exported\([^)]*\)' + false, starter) is not None, 'alarm screen starter: not exported')


def check_phone_components(apk):
    """Our phone watch-block components (watch part 5, joints critic N2): the Data Layer listener with the snooze
    messages, the watch-app capability and the heart rate and steps batches (DATA_CHANGED on /mod/health/batch/),
    the private starter and the check screen, not exported (opened by our dynamic shortcut)."""
    out = run([build_tool('aapt2'), 'dump', 'xmltree', '--file', 'AndroidManifest.xml', apk])
    blocks = component_blocks(out)
    missing = [c for c in MOD_PHONE_COMPONENTS if c not in blocks]
    check(not missing, f'phone APK declares our {len(MOD_PHONE_COMPONENTS)} watch components'
          + (f' (missing: {missing})' if missing else ''))
    listener = blocks.get('tk.glucodata.mod.watch.ModPhoneListener', '')
    check('com.google.android.gms.wearable.MESSAGE_RECEIVED' in listener
          and 'com.google.android.gms.wearable.DATA_CHANGED' in listener and '="/mod/health/batch/"' in listener,
          'phone listener: /mod/ messages and DATA_CHANGED of /mod/health/batch/')
    screen = blocks.get('tk.glucodata.mod.watch.ModWatchActivity', '')
    check(re.search(r'exported\([^)]*\)=(?:false|\(type 0x12\)0x0)\b', screen) is not None,
          'phone watch screen: not exported')
    starter = blocks.get('tk.glucodata.mod.watch.ModWatchStarter', '')
    check(re.search(r'exported\([^)]*\)=(?:false|\(type 0x12\)0x0)\b', starter) is not None, 'phone watch starter: not exported')


def component_blocks(xmltree):
    """Each activity/service/receiver/provider element of an `aapt2 dump xmltree` manifest, by its name."""
    blocks = {}
    for m in re.finditer(r'E: (?:service|activity|receiver|provider)\b'
                         r'(?:(?!\n\s*E: (?:service|activity|receiver|provider|application)\b)[\s\S])*', xmltree):
        name = re.search(r'A: (?:http://schemas.android.com/apk/res/android:)?name\([^)]*\)="([^"]+)"', m.group(0))
        if name:
            blocks[name.group(1)] = m.group(0)
    return blocks


def check_phone_permissions(apk):
    """Permissions nobody asks for: the manifest merger adds them for a library with an old targetSdkVersion;
    our Common/src/mobileMod/AndroidManifest.xml removes them."""
    perms = set(re.findall(r"^uses-permission(?:-sdk-23)?: name='([^']*)'", run([build_tool('aapt2'), 'dump', 'permissions', apk]), re.M))
    extra = sorted(p for p in MOD_PHONE_NOT_ASKED if p in perms)
    check(bool(perms) and not extra, 'phone APK does not ask for the phone state and the files (implied by a library)'
          + (f' - asks: {extra}' if extra else ''))


def check_wear_health(apk, xmltree):
    """Heart rate and steps (watch part 4b): exact permission names, the Health Services binding of our listener, the
    boot receiver's actions, the page's launcher entry, a private starter, and upstream's minSdk kept."""
    perms = set(re.findall(r"^uses-permission(?:-sdk-23)?: name='([^']*)'", run([build_tool('aapt2'), 'dump', 'permissions', apk]), re.M))
    missing = [p for p in MOD_WEAR_PERMISSIONS if p not in perms]
    check(not missing, f'wear APK requests our {len(MOD_WEAR_PERMISSIONS)} health permissions by their exact names'
          + (f' (missing: {missing})' if missing else ''))
    blocks = component_blocks(xmltree)
    listener = blocks.get('tk.glucodata.mod.health.hs.ModHealthListenerService', '')
    check('com.google.android.wearable.healthservices.permission.PASSIVE_DATA_BINDING' in listener,
          'health listener: bound only by Health Services (PASSIVE_DATA_BINDING)')
    boot = blocks.get('tk.glucodata.mod.health.hs.ModHealthBootReceiver', '')
    check('android.intent.action.BOOT_COMPLETED' in boot and 'android.intent.action.MY_PACKAGE_REPLACED' in boot,
          'health boot receiver: BOOT_COMPLETED and MY_PACKAGE_REPLACED')
    page = blocks.get('tk.glucodata.mod.health.HealthActivity', '')
    check('android.intent.category.LAUNCHER' in page, 'health page: own launcher entry')
    starter = blocks.get('tk.glucodata.mod.health.hs.ModHealthStarter', '')
    check(re.search(r'exported\([^)]*\)=(?:false|\(type 0x12\)0x0)\b', starter) is not None, 'health starter: not exported')
    sdk = re.search(r"^(?:minSdkVersion|sdkVersion):'([^']*)'", run([build_tool('aapt2'), 'dump', 'badging', apk]), re.M)
    check(sdk is not None and sdk.group(1) == UPSTREAM_WEAR_MIN_SDK,
          f"wear minSdk {sdk.group(1) if sdk else '?'} (upstream's {UPSTREAM_WEAR_MIN_SDK}; Health Services overridden)")


def const_only_resources():
    """Resources the wear sources reach via `const val X = R.type.name`, plus every upstream *_style_name.

    R8 resource shrinking misses these references (upstream 1.3.2 watch face crash: "String resource ID #0x0");
    Common/src/wearMod/res/raw/mod_keep.xml keeps them. Taken from the sources, so a new color fails loudly."""
    res = set()
    for f in glob.glob('Common/src/wear/java/**/*.kt', recursive=True):
        res.update(re.findall(r'const\s+val\s+\w+\s*(?::\s*Int\s*)?=\s*R\.(\w+)\.(\w+)',
                              open(f, encoding='utf-8').read()))
    strings = open('Common/src/wear/res/values/strings.xml', encoding='utf-8').read()
    res.update(('string', n) for n in re.findall(r'name="(\w+_style_name)"', strings))
    return sorted(res)


def check_watchface_resources(apk):
    """Each const-only resource exists in the wear APK and its id is used as a literal in the wear dex code."""
    wanted = const_only_resources()
    if not check(len(wanted) >= 13, f'const-only watch face resources found in sources: {len(wanted)}'):
        return
    out = run([build_tool('aapt2'), 'dump', 'resources', apk])
    ids = {(t, n): int(i, 16) for i, t, n in re.findall(r'resource (0x[0-9a-f]+) (\w+)/(\S+)', out)}
    missing = [f'{t}/{n}' for t, n in wanted if (t, n) not in ids]
    check(not missing, f'wear APK keeps {len(wanted)} watch face resources (mod_keep.xml)'
          + (f' (missing: {missing})' if missing else ''))
    literals = set()
    with zipfile.ZipFile(apk) as z:
        dexes = [n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n)]
        tmp = os.path.join(os.environ.get('RUNNER_TEMP', '/tmp'), 'mod-wear-dex')
        os.makedirs(tmp, exist_ok=True)
        for n in dexes:
            path = z.extract(n, tmp)
            code = run([build_tool('dexdump'), '-d', path])
            literals.update(int(h, 16) for h in re.findall(r'\bconst v\d+, .*// #([0-9a-f]{8})$', code, re.M))
            literals.update(int(h, 16) << 16 for h in re.findall(r'\bconst/high16 v\d+, .*// #([0-9a-f]{4})$', code, re.M))
            os.remove(path)
    unused = [f'{t}/{n}' for t, n in wanted if (t, n) in ids and ids[(t, n)] not in literals]
    check(not missing and not unused, f'wear code uses the real ids of {len(wanted)} watch face resources (not 0)'
          + (f' (not referenced: {unused})' if unused else ''))
    # Wear is built with the previous resource shrinker (mod/gradlew-mod.sh): no id in the code may point to a
    # resource it removed. Literals of a resource type that exists in the APK are taken as resource ids.
    types = {i >> 16 for i in ids.values()}
    known = set(ids.values())
    dangling = sorted(hex(x) for x in literals if x >> 16 in types and x not in known)
    check(not dangling, f'wear code: every resource id in the code exists in the APK ({len(literals)} literals)'
          + (f' (missing: {dangling[:20]})' if dangling else ''))


def xml_drawable_classes():
    """Classes that drawable XML of the wear sources inflates by name (<drawable class="..."> or <a.b.C>)."""
    found = {}
    for f in glob.glob('Common/src/wear*/res/drawable*/*.xml'):
        m = re.search(r'<(?:drawable\s[^>]*?class="([\w.$]+)"|([a-z]\w*(?:\.\w+)+)[\s>/])', open(f, encoding='utf-8').read())
        if m:
            found.setdefault(m.group(1) or m.group(2), []).append(os.path.basename(f))
    return found


def check_xml_drawable_constructors(apk):
    """Each class inflated from drawable XML keeps its no-arg constructor in the wear dex (mod/proguard-mod.pro).

    Wear `mod` uses the previous resource shrinker, which does not keep these constructors itself: without the
    rule the watch face crashed with NoSuchMethodException: ComplicationDrawable.<init> []."""
    classes = xml_drawable_classes()
    if not check(classes, f'classes inflated from wear drawable XML found in sources: {sorted(classes)}'):
        return
    ctors = set()
    with zipfile.ZipFile(apk) as z:
        tmp = os.path.join(os.environ.get('RUNNER_TEMP', '/tmp'), 'mod-wear-dex-ctor')
        os.makedirs(tmp, exist_ok=True)
        for n in [n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n)]:
            path = z.extract(n, tmp)
            cls, after_init = None, False
            for line in run([build_tool('dexdump'), path]).splitlines():
                m = re.match(r"\s*Class descriptor\s*:\s*'L([^;]+);'", line)
                if m:
                    cls, after_init = m.group(1).replace('/', '.'), False
                elif re.match(r"\s*name\s*:\s*'<init>'", line):
                    after_init = True
                else:
                    if after_init and cls and re.match(r"\s*type\s*:\s*'\(\)V'", line):
                        ctors.add(cls)
                    after_init = False
            os.remove(path)
    for c, files in sorted(classes.items()):
        check(c in ctors, f'wear dex: {c} has its no-arg constructor (inflated from {len(files)} drawable XML)')


MOD_STARTER = 'tk.glucodata.mod.carelink.ModCareLinkStarter'
# The pump data components of Common/src/mobileMod/AndroidManifest.xml that keep their old CareLink names: the starter
# (one-time cleanup of the removed cloud, the pump launcher shortcut) and the old window, which only forwards to the
# pump window (joint branch, critic of part 6, C6-1: the manifest is merged by hand when blocks meet).
MOD_CARELINK_COMPONENTS = [MOD_STARTER, 'tk.glucodata.mod.carelink.CareLinkActivity']
# The CareLink cloud is removed (series "pump over Bluetooth", part 2, D1): none of its components may come back in the
# phone manifest, e.g. with a merge of an older branch.
CLOUD_COMPONENTS = ['tk.glucodata.mod.carelink.CareLinkLoginActivity', 'tk.glucodata.mod.carelink.CareLinkAlarmReceiver',
                    'tk.glucodata.mod.carelink.CareLinkBootReceiver']
# Strings only the cloud code had, in the dex string pool even after R8 renames the classes: the cloud's discovery
# address (CareLinkConfig.DISCOVERY_URL before D1, host and path apart) and the markers of the old CareLink trial.
# Not the names the one-time cleanup still uses (CareLinkAlarmReceiver, mod-carelink-poll: CareLinkCloudCleanup).
CLOUD_DEX_MARKERS = [b'clcloud.minimed.eu', b'/connect/carepartner/', b'tk.glucodata.ng.mod.CARELINK_TRIAL',
                     b'ModCareLinkTrial']
# Without the cloud's boot receiver only upstream's own one starts the process after a reboot; ModPumpStarter then arms
# the pump watchdog (critic of the briefs, C-8, C-9).
UPSTREAM_BOOT_RECEIVER = 'tk.glucodata.NumAlarm'
# Every pump-over-Bluetooth component of the same manifest (series part 2, part B2c): without the starter the link does
# not start with the process, without the watchdog nothing brings a stuck link back, without the update receiver the
# link waits for the next process start after an update - the pump data would stop quietly.
MOD_PUMPBT_STARTER = 'tk.glucodata.mod.pumpbt.ModPumpStarter'
MOD_PUMPBT_COMPONENTS = [MOD_PUMPBT_STARTER, 'tk.glucodata.mod.pumpbt.PumpBtActivity',
                         'tk.glucodata.mod.pumpbt.PumpBtWatchdogReceiver',
                         'tk.glucodata.mod.pumpbt.PumpBtUpdateReceiver']
NOT_EXPORTED = r'exported\([^)]*\)=(?:false|\(type 0x12\)0x0)\b'
# The made-up pump over Bluetooth (series part 2, part P; Common/src/modTrial/.../mod/pumpbt/trial): the class itself -
# its type descriptor, which only a defined or referenced class puts into the dex (mod/proguard-mod-trial.pro keeps its
# name in a test build) - and the strings only its code has (command action, log tag). Not the class name in dotted
# form: ModPumpStarter.TRIAL_ENTRY holds it as a string constant and a candidate keeps it (critic B2c, N10).
PUMP_TRIAL_MARKERS = [b'Ltk/glucodata/mod/pumpbt/trial/PumpBtTrialEntry;', b'tk.glucodata.ng.mod.PUMPBT_TRIAL',
                      b'ModPumpBtTrial']
TRIALS = [('made-up Bluetooth pump', PUMP_TRIAL_MARKERS)]


def dex_marker_hits(apk, markers=PUMP_TRIAL_MARKERS):
    """Which of [markers] occur in the raw dex files of [apk] (the string pool holds them whole)."""
    found = set()
    with zipfile.ZipFile(apk) as z:
        dexes = [n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n)]
        for n in dexes:
            raw = z.read(n)
            found.update(m.decode() for m in markers if m in raw)
    return dexes, found


def check_trial(phone, release):
    """Test build (N = 0): every marker of each trial (the made-up Bluetooth pump) is in the phone dex - otherwise a
    trial vanished silently. Candidate (N >= 1): none of them, in the dex or in the manifest."""
    tree = manifest_tree(phone) if release != 0 else ''
    for what, markers in TRIALS:
        dexes, found = dex_marker_hits(phone, markers)
        names = [m.decode() for m in markers]
        if release == 0:
            missing = sorted(set(names) - found)
            check(dexes and not missing, f'phone dex (test build): {what} markers present {sorted(found)}'
                  + (f' (missing: {missing})' if missing else ''))
        else:
            in_manifest = [m for m in names if m in tree]
            check(dexes and not found and not in_manifest,
                  f'phone (candidate -mod{release}): no {what} marker in {len(dexes)} dex file(s) or the manifest'
                  + (f' (found: {sorted(found) + in_manifest})' if found or in_manifest else ''))


def manifest_tree(apk):
    return run([build_tool('aapt2'), 'dump', 'xmltree', '--file', 'AndroidManifest.xml', apk])


def cloud_components_found(blocks):
    """CareLink cloud components (CLOUD_COMPONENTS) among the manifest blocks of component_blocks."""
    return [c for c in CLOUD_COMPONENTS if c in blocks]


def boot_receiver_ok(blocks):
    """Upstream's boot receiver is in the manifest and listens to BOOT_COMPLETED."""
    return 'android.intent.action.BOOT_COMPLETED' in blocks.get(UPSTREAM_BOOT_RECEIVER, '')


def check_cloud_gone(phone, blocks):
    """The removed CareLink cloud stays removed: none of its components in the phone manifest, none of its strings in
    the phone dex (test build and candidate alike), and upstream's boot receiver - the only one left to start the
    process after a reboot - is there with BOOT_COMPLETED."""
    found = cloud_components_found(blocks)
    check(not found, f'phone manifest: none of the {len(CLOUD_COMPONENTS)} components of the removed CareLink cloud'
          + (f' (found: {found})' if found else ''))
    dexes, hits = dex_marker_hits(phone, CLOUD_DEX_MARKERS)
    check(dexes and not hits, f'phone dex: no string of the removed CareLink cloud in {len(dexes)} dex file(s)'
          + (f' (found: {sorted(hits)})' if hits else ''))
    check(boot_receiver_ok(blocks), f'phone manifest: upstream boot receiver {UPSTREAM_BOOT_RECEIVER} with BOOT_COMPLETED'
          ' (after a reboot it starts the process, ModPumpStarter arms the pump watchdog)')


def check_mod_components(phone, wear, release):
    """Our phone-only code (pump data, pump over Bluetooth): the pump data components with old CareLink names and every
    pump-over-Bluetooth component declared in Common/src/mobileMod/AndroidManifest.xml are in the phone APK, the
    update receiver with its action; nothing of the removed CareLink cloud is left (check_cloud_gone). The watch gets
    none of our phone-only code: no class of tk.glucodata.mod.carelink (the pump data writers and notifications keep
    that package) and none of the phone components of the watch block. Our watch classes (tk.glucodata.mod.watch,
    .health; check_wear_components) do belong there - joint branch, critic of part 6, V6-1: the former 'no
    tk.glucodata.mod.* in the watch' predates the watch block. Searched with the dot / slash after `mod`: the package
    itself is tk.glucodata.ng.mod. The made-up Bluetooth pump: in a test build, not in a candidate (check_trial)."""
    check_trial(phone, release)
    tree = manifest_tree(phone)
    blocks = component_blocks(tree)
    missing = [c for c in MOD_CARELINK_COMPONENTS if c not in blocks]
    check(not missing and f'{PACKAGE}.mod-carelink' in tree,
          f'phone manifest: our {len(MOD_CARELINK_COMPONENTS)} pump data components with old CareLink names (starter,'
          f' forwarding window; authority {PACKAGE}.mod-carelink) - source set mobileMod is in the build'
          + (f' (missing: {missing})' if missing else ''))
    check_cloud_gone(phone, blocks)
    missing = [c for c in MOD_PUMPBT_COMPONENTS if c not in blocks]
    check(not missing and f'{PACKAGE}.mod-pumpbt' in tree,
          f'phone manifest: our {len(MOD_PUMPBT_COMPONENTS)} pump-over-Bluetooth components (authority {PACKAGE}.mod-pumpbt)'
          + (f' (missing: {missing})' if missing else ''))
    update = blocks.get('tk.glucodata.mod.pumpbt.PumpBtUpdateReceiver', '')
    check('android.intent.action.MY_PACKAGE_REPLACED' in update, 'pump update receiver: MY_PACKAGE_REPLACED')
    private = [c for c in (MOD_PUMPBT_STARTER, 'tk.glucodata.mod.pumpbt.PumpBtWatchdogReceiver')
               if re.search(NOT_EXPORTED, blocks.get(c, '')) is None]
    check(not private, 'pump starter and watchdog receiver: not exported' + (f' (exported: {private})' if private else ''))
    wtree = manifest_tree(wear)
    bad = sorted(set(re.findall(r'tk\.glucodata\.mod\.(?:carelink|pumpbt)[\w.$]*', wtree))
                 | {c for c in MOD_PHONE_COMPONENTS if c in wtree})
    check(not bad and 'mod-carelink' not in wtree and 'mod-pumpbt' not in wtree,
          'wear manifest: none of our phone components (CareLink, pump over Bluetooth, watch block phone side)'
          + (f' (found: {bad[:10]})' if bad else ''))
    phone_only = [c.replace('.', '/') for c in MOD_PHONE_COMPONENTS]
    hits = set()
    with zipfile.ZipFile(wear) as z:
        tmp = os.path.join(os.environ.get('RUNNER_TEMP', '/tmp'), 'mod-wear-dex-ours')
        os.makedirs(tmp, exist_ok=True)
        dexes = [n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n)]
        for n in dexes:
            path = z.extract(n, tmp)
            dump = run([build_tool('dexdump'), path])
            hits.update(re.findall(r'Ltk/glucodata/mod/carelink/[\w/$]+', dump))
            hits.update(f'L{c};' for c in phone_only if f'L{c};' in dump)
            with open(path, 'rb') as f:
                raw = f.read()
            if b'tk/glucodata/mod/carelink' in raw or b'tk.glucodata.mod.carelink' in raw:
                hits.add(f'(string in {n})')
            os.remove(path)
    check(dexes and not hits, f'wear dex: no phone-only class of ours (CareLink, watch block phone side) in '
          f'{len(dexes)} dex file(s)' + (f' (found: {sorted(hits)[:10]})' if hits else ''))


# Pairing insurance: the Bluetooth helper (mod/bthelper) inside the phone APK (mod/mod-init.gradle puts it there).
HELPER_ASSET = 'assets/mod_bthelper.apk'
HELPER_PACKAGE = 'tk.glucodata.ng.mod.bthelper'
# Bluetooth may be turned off by an app only up to this target (RESTRICT_ENABLE_DISABLE from 33 on)
HELPER_MAX_TARGET = 32


def helper_badging(apk):
    """Package and targetSdk of [apk] (aapt2 dump badging)."""
    out = run([build_tool('aapt2'), 'dump', 'badging', apk])
    pkg = re.search(r"^package: name='([^']*)'", out, re.M)
    target = re.search(r"^targetSdkVersion:'(\d+)'", out, re.M)
    return (pkg.group(1) if pkg else None), (int(target.group(1)) if target else None)


def check_helper(phone, wear, mode, phone_certs):
    """The Bluetooth helper: in the phone APK as assets/mod_bthelper.apk, package tk.glucodata.ng.mod.bthelper,
    targetSdk at most 32, not signed with an upstream key; its certificate = the phone APK's (release: = mod-cert.sha256).
    A test build may carry a helper signed with our key while the phone APK has the one-time key (tools/device-build.py
    signs the phone APK afterwards, the helper before: -PmodHelperApk) - then the helper's certificate is ours.
    Not in the wear APK."""
    import tempfile
    with zipfile.ZipFile(wear) as z:
        check(HELPER_ASSET not in z.namelist(), f'wear APK: no {HELPER_ASSET} (the helper is for the phone only)')
    with zipfile.ZipFile(phone) as z:
        if not check(HELPER_ASSET in z.namelist(), f'phone APK: {HELPER_ASSET} present (pairing insurance)'):
            return
        data = z.read(HELPER_ASSET)
    tmp = tempfile.mkdtemp(prefix='mod-check-helper-')
    path = os.path.join(tmp, 'mod_bthelper.apk')
    try:
        with open(path, 'wb') as f:
            f.write(data)
        pkg, target = helper_badging(path)
        check(pkg == HELPER_PACKAGE, f'helper: package {pkg} (expected {HELPER_PACKAGE})')
        check(target is not None and target <= HELPER_MAX_TARGET,
              f'helper: targetSdk {target} <= {HELPER_MAX_TARGET} (a higher target may not turn Bluetooth off)')
        certs = apk_cert(path)
        for what, digest in upstream_certs().items():
            check(digest not in certs, f'helper: not signed with {what}')
        ours = norm_hex(open('mod/mod-cert.sha256').read())
        if mode == 'release':
            check(certs == phone_certs and certs == {ours},
                  'helper: signed with the phone APK\'s key = our key (mod/mod-cert.sha256)')
        else:
            same = certs == phone_certs
            check(bool(certs) and (same or certs == {ours}),
                  'helper: signed with the phone APK\'s key' + ('' if same else ' - no: with our key (mod/mod-cert.sha256), '
                                                               'the phone is signed afterwards (tools/device-build.py)'))
    finally:
        if os.path.exists(path):
            os.remove(path)
        os.rmdir(tmp)


def check_upstream_hooks():
    """Upstream files of HEAD: only MOD-HOOK changes within the budget - mod/check-hooks.py (marks <-> mod/HOOKS.md,
    every changed hunk next to a mark, at most 15 files and 60 lines). Replaced "0 changes in upstream files" so that
    the first hook does not turn every build red; needs upstream/main fetched."""
    p = subprocess.run([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), 'check-hooks.py'),
                        '--ref', 'HEAD'], capture_output=True, text=True, encoding='utf-8', errors='replace')
    for line in (p.stdout + p.stderr).strip().splitlines():
        print('      ' + line)
    check(p.returncode == 0, 'upstream files: only hooks, within the budget (mod/check-hooks.py, lines above)')


def check_manifest(path, phone, phone_code):
    """update-manifest.json = the phone APK: package, versionCode, file name, size, sha256; schema 1."""
    m = json.load(open(path, encoding='utf-8'))
    check(m.get('schema') == 1, f'manifest: schema {m.get("schema")} (updater understands 1)')
    check(m.get('versionCode') == phone_code, f'manifest: versionCode {m.get("versionCode")} = phone APK {phone_code}')
    arts = m.get('artifacts') or []
    check(len(arts) == 1 and arts[0].get('applicationId') == PACKAGE,
          f'manifest: exactly one artifact, for {PACKAGE} (wear never offered to a phone)')
    if arts:
        data = open(phone, 'rb').read()
        art = arts[0]
        check(art.get('file') == os.path.basename(phone), f'manifest: file {art.get("file")} = phone asset name')
        check(art.get('size') == len(data), f'manifest: size {art.get("size")} = {len(data)}')
        check(art.get('sha256') == hashlib.sha256(data).hexdigest(), 'manifest: sha256 = phone APK')


def _tree_component(kind, name, actions=()):
    """One component of an `aapt2 dump xmltree` manifest, in its format (made-up input for the self-test)."""
    attr = 'A: http://schemas.android.com/apk/res/android:name(0x01010003)="{0}" (Raw: "{0}")'
    lines = [f'      E: {kind} (line=1)', '        ' + attr.format(name)]
    if actions:
        lines.append('        E: intent-filter (line=2)')
        for a in actions:
            lines += ['          E: action (line=3)', '            ' + attr.format(a)]
    return '\n'.join(lines) + '\n'


def self_test():
    """--self-test: check_cloud_gone's parts on made-up manifests and dex files - red on what the cloud left (the
    manifest and dex of a build before its removal), green without it; the same for upstream's name left in a text. No
    APK, no build tools."""
    import tempfile
    head = '  E: manifest (line=1)\n    E: application (line=2)\n'
    boot = _tree_component('receiver', UPSTREAM_BOOT_RECEIVER,
                           ['android.intent.action.BOOT_COMPLETED', 'android.intent.action.QUICKBOOT_POWERON'])
    ours = (_tree_component('provider', MOD_STARTER) + _tree_component('activity', 'tk.glucodata.mod.carelink.CareLinkActivity')
            + _tree_component('receiver', 'tk.glucodata.mod.pumpbt.PumpBtUpdateReceiver',
                              ['android.intent.action.MY_PACKAGE_REPLACED']))
    old = component_blocks(head + boot + ours + _tree_component('activity', CLOUD_COMPONENTS[0])
                           + _tree_component('receiver', CLOUD_COMPONENTS[1])
                           + _tree_component('receiver', CLOUD_COMPONENTS[2], ['android.intent.action.BOOT_COMPLETED',
                                                                               'android.intent.action.MY_PACKAGE_REPLACED']))
    new = component_blocks(head + boot + ours)
    no_boot = component_blocks(head + ours + _tree_component('receiver', UPSTREAM_BOOT_RECEIVER,
                                                             ['android.intent.action.QUICKBOOT_POWERON']))
    check(cloud_components_found(old) == CLOUD_COMPONENTS, 'self-test: the cloud components of an old manifest are found')
    check(cloud_components_found(new) == [], 'self-test: a manifest without the cloud has none of its components')
    check(boot_receiver_ok(new) and boot_receiver_ok(old), 'self-test: upstream boot receiver with BOOT_COMPLETED is seen')
    check(not boot_receiver_ok(no_boot) and not boot_receiver_ok(component_blocks(head + ours)),
          'self-test: upstream boot receiver without BOOT_COMPLETED or missing is red')
    texts = ('  type string id=12 entryCount=3\n'
             '    resource 0x7f120001 string/app_name\n      () "GlucyMod"\n'
             '    resource 0x7f120002 string/loss_description\n      () "GlucyMod has lost contact"\n{}'
             '    resource 0x7f120003 string/glucy_rename_title\n      () "JugglucoNG is now Glucy"\n')
    named, left = brand_texts(resource_blocks(texts.format('      (sv) "Glucy har tappat kontakten"\n')))
    check(named == 2 and len(left) == 1 and left[0].startswith('string/loss_description (sv)'),
          "self-test: upstream's name left in one language is found")
    named, left = brand_texts(resource_blocks(texts.format('      (sv) "GlucyMod har tappat kontakten"\n')))
    check(named == 3 and not left, "self-test: texts with our name are fine, their notice about their own name too")
    named, left = brand_texts(resource_blocks(texts.format('      (sv) "GlucyMod, see github.com/ctqvva/Glucy"\n')))
    check(named == 3 and not left, "self-test: the address of upstream's repository is not their name left in a text")
    source = '<path android:pathData="M1 1\n    L2 2Z"/> <!-- <path android:pathData="M9 9"/> --> <path android:pathData="@string/p"/>'
    built = 'A: http://schemas.android.com/apk/res/android:pathData(0x01010405)="M1 1     L2 2Z" (Raw: "M1 1     L2 2Z")'
    check(picture_paths(source) == picture_paths(built) == {'M1 1 L2 2Z'},
          'self-test: a path written over several lines is the same in the APK; a comment and a reference are no paths')
    tmp = tempfile.mkdtemp(prefix='mod-check-apk-selftest-')
    try:
        def apk(name, dex):
            path = os.path.join(tmp, name)
            with zipfile.ZipFile(path, 'w') as z:
                z.writestr('classes.dex', b'dex\n035\0' + dex)
                z.writestr('classes2.dex', b'dex\n035\0 Ltk/glucodata/mod/carelink/CareLinkCloudCleanup; mod-carelink-poll'
                           b' tk.glucodata.mod.carelink.CareLinkAlarmReceiver')
            return path
        url = b'https://clcloud.minimed.eu/connect/carepartner/v13/discover/android/3.6'
        _, hits = dex_marker_hits(apk('old.apk', url + b' tk.glucodata.ng.mod.CARELINK_TRIAL'), CLOUD_DEX_MARKERS)
        check(hits == {'clcloud.minimed.eu', '/connect/carepartner/', 'tk.glucodata.ng.mod.CARELINK_TRIAL'},
              f'self-test: the cloud strings of an old dex are found {sorted(hits)}')
        _, hits = dex_marker_hits(apk('trial.apk', b'ModCareLinkTrial'), CLOUD_DEX_MARKERS)
        check(hits == {'ModCareLinkTrial'}, 'self-test: the old CareLink trial alone is found')
        dexes, hits = dex_marker_hits(apk('new.apk', b'Ltk/glucodata/mod/pumpbt/PumpBtSource; https://raw.githubusercontent.com/'),
                                      CLOUD_DEX_MARKERS)
        check(len(dexes) == 2 and not hits, 'self-test: the cleanup\'s own names and the pump code are not cloud strings')
    finally:
        for f in os.listdir(tmp):
            os.remove(os.path.join(tmp, f))
        os.rmdir(tmp)
    print(f'\n{len(failures)} check(s) failed' if failures else '\nAll checks passed')
    sys.exit(1 if failures else 0)


def trial_absent(phone):
    """--trial-absent: a phone APK built like a candidate (-PmodRelease=1, one-time key) inside the test build job has
    no made-up Bluetooth pump. Only that - no wear, signature or update manifest checks."""
    pkg, code, name, _ = badging(phone)
    m = re.search(r'-mod(\d+)$', name)
    release = int(m.group(1)) if m else 0
    check(pkg == PACKAGE and release >= 1, f'phone: package {pkg}, versionName {name} is a candidate build (-modN, N >= 1)')
    if release >= 1:
        check_trial(phone, release)
    print(f'\n{len(failures)} check(s) failed' if failures else '\nAll checks passed')
    sys.exit(1 if failures else 0)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--trial-absent', metavar='PHONE_APK',
                    help='only: the made-up Bluetooth pump is not in this candidate-like phone APK')
    ap.add_argument('--self-test', action='store_true',
                    help='only: the checks of the removed CareLink cloud and of our name in the texts on made-up input '
                         '(no APK, no build tools)')
    ap.add_argument('--phone')
    ap.add_argument('--wear')
    ap.add_argument('--release', type=int)
    ap.add_argument('--mode', choices=['test', 'release'])
    ap.add_argument('--no-vendor', action='store_true')
    ap.add_argument('--manifest', help='update-manifest.json to check against the phone APK')
    a = ap.parse_args()
    if a.self_test:
        self_test()
    if a.trial_absent:
        trial_absent(a.trial_absent)
    missing = [f'--{n}' for n in ('phone', 'wear', 'release', 'mode') if getattr(a, n) is None]
    if missing:
        ap.error(f'required: {" ".join(missing)} (or --trial-absent PHONE_APK alone)')
    codes = {}
    certs_of = {}

    up_code = int(build_gradle_value('appVersionCode'))
    expect = {'phone': up_code * 100 + a.release, 'wear': 1000000 + up_code * 100 + a.release}
    variant_dirs = {'phone': 'mobileMod', 'wear': 'wearMod'}

    for kind, apk in (('phone', a.phone), ('wear', a.wear)):
        pkg, code, name, labels = badging(apk)
        codes[kind] = code
        check(pkg == PACKAGE, f'{kind}: package {pkg}')
        check(code == expect[kind], f'{kind}: versionCode {code} (expected {expect[kind]})')
        check(name.endswith(f'-mod{a.release}'), f'{kind}: versionName {name} ends with -mod{a.release}')
        bc = buildconfig_version_code(variant_dirs[kind])
        check(bc == code, f'{kind}: BuildConfig.VERSION_CODE {bc} = APK {code}')
        wrong = {k or 'default': v for k, v in labels.items() if v != APP_NAME}
        check(labels and not wrong, f'{kind}: app label "{APP_NAME}" in {len(labels)} locales'
              + (f' (other: {wrong})' if wrong else ''))
        certs = apk_cert(apk)
        certs_of[kind] = certs
        for what, digest in upstream_certs().items():
            check(digest not in certs, f'{kind}: not signed with {what}')
        if a.mode == 'release':
            ours = norm_hex(open('mod/mod-cert.sha256').read())
            check(certs == {ours}, f'{kind}: signed with our key (mod/mod-cert.sha256)')

    check_brand(a.phone, 'phone')
    check_brand(a.wear, 'wear')
    check_native()
    check_watchface_name(a.wear)
    check_phone_permissions(a.phone)
    check_novalue(a.wear, a.phone)
    check_wear_components(a.wear)
    check_phone_components(a.phone)
    check_watchface_resources(a.wear)
    check_xml_drawable_constructors(a.wear)
    check_mod_components(a.phone, a.wear, a.release)
    check_helper(a.phone, a.wear, a.mode, certs_of['phone'])
    if not a.no_vendor:
        check_vendor(a.phone)
    check_upstream_hooks()
    if a.manifest:
        check_manifest(a.manifest, a.phone, codes['phone'])
    elif a.mode == 'release':
        fail('--mode release needs --manifest (every release carries update-manifest.json)')

    print(f'\n{len(failures)} check(s) failed' if failures else '\nAll checks passed')
    sys.exit(1 if failures else 0)


if __name__ == '__main__':
    main()
