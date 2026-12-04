# Tested devices

MaterialTV runs on Android 12+ TVs that run ARMv7 apps. These devices were set up and checked by hand; other
Google TV devices with the same chip and firmware family should behave the same way.

| | Xiaomi TV Stick 4K (2nd gen) | Xiaomi TV Box S (3rd gen) 4K |
|---|---|---|
| Model | `MiTV-AFMU1` | `MiTV-AFMU0` |
| Chip | Amlogic S905X5M | Amlogic S905X5M |
| Apps run as | `armeabi-v7a` (32-bit) | `armeabi-v7a` (32-bit) |
| RAM / storage | 2 GB / 8 GB | 2 GB / 32 GB |
| OS | Google TV 14 | Google TV 14 |
| Checked | 2026-12-03/04 | 2026-12-04 |

## What works

| Feature | Stick | Box S |
|---|---|---|
| Home (set with `cmd package set-home-activity`) | Yes | Yes |
| Dock from `dock.txt`, Now Playing, synced lyrics, weather | Yes | Yes |
| Screensaver | Yes | Yes |
| Voice typing offline, English and Indonesian ([voice-typing.md](voice-typing.md)) | Yes (test app); Gboard with the remote not yet tried | Yes (test app); CONFIRMED: Gboard with the remote (English and Indonesian) |
| Remote shortcuts through CleanYourTV's key helper (`app_keys`) | Yes: YouTube, Netflix, Prime Video → Vidio, Xiaomi TV+, APPS → All apps, hold Home → mute | CONFIRMED with the real remote: YouTube, Prime Video → Vidio, APPS → All apps, hold Home → mute |

Both devices use Google's offline speech packs: en-US v3072 and id-ID v3059.

## Device notes

- **Home button.** Google TV's own launcher outranks other home apps. On both devices it is disabled, so
  `set-home-activity` is enough; `HomeKeyService` is not needed there.
- **Remote buttons.** On these firmwares the YouTube, APPS and Prime Video buttons are global keys handled by the
  system (YouTube and APPS go to Google TV's launcher, Prime Video to Xiaomi's `mitv.service`). With Google TV's
  launcher disabled, YouTube and APPS do nothing until a key helper maps them. Shell-injected key events
  (`input keyevent`) don't reach the key helper on the Box S, so test buttons with the real remote.
- **Remote microphone (Box S).** Gboard voice typing with the remote mic failed at first because the secure setting
  `voice_interaction_service` was empty: Assistant got no remote audio ("PFD was not requested within 15 seconds").
  Fixed with `adb shell settings put secure voice_interaction_service com.google.android.katniss/.search.serviceapi.KatnissVoiceInteractionService`.
  The cause is unknown; check this setting if the mic button fails on another device.
- **Remote mic cutting out mid-sentence (Box S, 2026-12-04).** The remote lost its Bluetooth link about 1 s after the mic opened (`on_le_disconnect … CONNECTION_TIMEOUT`, then `AtvRemote.VoiceOverBle: … mic open error (code: 4)`), so Assistant got no audio and closed with no speech. Fresh remote batteries fixed it; streaming mic audio draws the most power. If it persists, re-pair the remote in Settings → Remotes & Accessories.
- **Box S file transfer.** `adb install` and `adb push` run at full speed. On the stick they are very slow
  over Wi-Fi; stream large files with `nc` instead.
- **Performance setup used on both:** daily apps precompiled with `pm bg-dexopt-job`; Netflix, Vidio, Xiaomi
  TV+ and TV Hub set to `RUN_IN_BACKGROUND ignore` (not YouTube: casting; not Spotify: music); Wi-Fi and
  Bluetooth background scanning off; no RAM cleaners or process limits.
