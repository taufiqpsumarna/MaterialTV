---
name: materialtv-google-tv-device
description: Build MaterialTV and install, set up, update or troubleshoot it on a Google TV / Android TV device over
  ADB (Xiaomi TV Stick 4K 2nd gen MiTV-AFMU1, Xiaomi TV Box S 3rd gen MiTV-AFMU0, or similar). Use for checking
  device compatibility (Android version, ABI), setting MaterialTV as Home, granting Now Playing / usage / screensaver
  access, remote button or remote mic problems, and recording a newly tested device in docs/devices.md.
---

# MaterialTV on a Google TV device

References: [README](../../../README.md#set-as-default-launcher), [docs/devices.md](../../../docs/devices.md),
[docs/configuration.md](../../../docs/configuration.md), [AGENTS.md](../../../AGENTS.md#quick-start).
Use `<TV_IP>` for the TV's address; never commit real IPs, keys or device evidence.

## 1. Check the device

```sh
adb connect <TV_IP>:5555
adb shell getprop ro.build.version.sdk        # needs 31+ (Android 12)
adb shell getprop ro.product.cpu.abilist      # must contain armeabi-v7a
adb shell getprop ro.product.model
```

The APK ships native libraries for `armeabi-v7a` only. A 64-bit-only device fails with
`INSTALL_FAILED_NO_MATCHING_ABIS`. Tested: both Xiaomi devices (Amlogic S905X5M, Google TV 14, apps run as
`armeabi-v7a`). Other devices of the same chip and firmware family should behave the same; don't claim it unchecked.

## 2. Build

```sh
python3 scripts/prepare-voice.py   # once: pinned ARMv7 sherpa-onnx/ONNX Runtime libraries into jni/lib/
export ANDROID_HOME=/path/to/android-sdk JAVA_HOME=/path/to/jdk-17
./build.sh                         # build/material-tv-launcher.apk, debug key unless KEYSTORE/KEYSTORE_PASS/KEY_ALIAS
```

Updating an installed copy needs the same signing key. `bash tests/voice/run.sh` runs the device-free tests.

## 3. Install and set up

`./install.sh <TV_IP>` does all of this (and `./uninstall.sh <TV_IP>` undoes it). By hand:

```sh
adb install -r build/material-tv-launcher.apk
adb shell cmd package set-home-activity --user 0 com.rampey.materialtv/.HomeActivity
adb shell cmd notification allow_listener com.rampey.materialtv/com.rampey.materialtv.MediaListener
adb shell cmd appops set com.rampey.materialtv GET_USAGE_STATS allow
adb shell settings get secure screensaver_components     # save to undo
adb shell settings put secure screensaver_components com.rampey.materialtv/.Screensaver
```

- Google TV's own launcher outranks other home apps. Where it is still enabled, add
  `com.rampey.materialtv/com.rampey.materialtv.HomeKeyService` to `enabled_accessibility_services` (append, keep
  the existing services; `install.sh` does this). On both tested Xiaomi devices it was disabled, so
  `set-home-activity` alone was enough.
- Optional: `dock.txt` / `weather.txt` in `/sdcard/Android/data/com.rampey.materialtv/files/`
  (docs/configuration.md); voice typing: the `materialtv-voice-typing` skill.

## 4. Troubleshooting

- **Remote buttons.** On these firmwares YouTube and APPS are global keys handled by Google TV's launcher, Prime
  Video by Xiaomi's `mitv.service`. With Google TV's launcher disabled, YouTube and APPS do nothing until a key
  helper maps them; APPS can send `com.rampey.materialtv.action.SHOW_APPS`. Shell-injected `input keyevent`
  doesn't reach the key helper on the Box S: test with the real remote.
- **Remote mic fails** (Assistant logs "PFD was not requested within 15 seconds"): check
  `adb shell settings get secure voice_interaction_service`; if empty, set
  `com.google.android.katniss/.search.serviceapi.KatnissVoiceInteractionService`.
- **Remote mic cuts out mid-sentence** (`on_le_disconnect … CONNECTION_TIMEOUT`, then
  `AtvRemote.VoiceOverBle: … mic open error (code: 4)`): fresh remote batteries; streaming mic audio draws the
  most power. If it persists, re-pair in Settings → Remotes & Accessories.
- **Slow `adb install` / `adb push` on the stick over Wi-Fi**: stream large files with `nc` instead. The Box S
  transfers at full speed.
- **No Now Playing card**: notification access is missing, or the app publishes no media session.

## 5. Record a tested device

Add a column to the tables in `docs/devices.md` (model, chip, `abilist`, RAM/storage, OS, date checked, what
works) and a short note for anything device-specific. Keep IPs, serials and personal names out.
