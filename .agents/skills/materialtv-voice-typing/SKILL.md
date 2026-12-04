---
name: materialtv-voice-typing
description: Set up, test or undo MaterialTV as the Google TV system speech recognizer for Gboard voice typing
  (offline English and Indonesian through Google's packs), download offline language packs over ADB, add
  Indonesian to Gboard, and debug the recognizer with logcat or the dictation probe. Use for voice typing,
  voice_recognition_service, AssistRecognitionService or offline speech packs on a Google TV. Not for Gemini
  voice / the Ask button (see AGENTS.md#gemini-voice-preview).
---

# MaterialTV voice typing

Reference: [docs/voice-typing.md](../../../docs/voice-typing.md), [docs/privacy.md](../../../docs/privacy.md).
Checked on a Xiaomi TV Stick 4K (2nd gen) and a Xiaomi TV Box S (3rd gen) 4K, Google TV 14.

## How it works

- Gboard TV's mic (hold the remote's mic key while a text field has focus) uses the system speech recognizer,
  secure setting `voice_recognition_service`. The remote's Assistant button opens Google Assistant instead.
- `AssistRecognitionService` runs in `com.rampey.materialtv:speech`. If Google's speech service
  (`com.google.android.tts`) is installed, it passes each request to it unchanged except the language:
  `in` / `in-ID` / `in_ID` becomes `id-ID`. Gboard asks for `in`, which Google's service would serve online only.
- Only if Google's service is missing or can't be started: on-device Whisper (English or Indonesian), with a
  sherpa-onnx Whisper export (multilingual for Indonesian) pushed to
  `/sdcard/Android/data/com.rampey.materialtv/files/asr/` (`whisper-encoder.onnx`, `whisper-decoder.onnx`,
  `tokens.txt`). There is no in-app download. Without it requests fail with "language unavailable".
- MaterialTV makes no network request for voice typing. Google's service still decides online vs offline.

## 1. Download offline packs

```sh
adb connect <TV_IP>:5555
adb shell 'am start -a com.google.recognition.action.DOWNLOAD_LANGUAGE --es android.speech.extra.LANGUAGE en-US'
adb shell 'am start -a com.google.recognition.action.DOWNLOAD_LANGUAGE --es android.speech.extra.LANGUAGE id-ID'
```

In the dialog press D-pad Right twice to focus **Download**, then OK. The dialog also appears when the pack is
already installed (`logcat` shows `LPRequestClient` "already installed"). Sizes seen: en-US v3072 (about 62 MB),
id-ID v3059 (about 38 MB). The pack settings screen is not exported; ADB cannot open it.

## 2. Add Indonesian to Gboard (on the TV)

Gboard Settings > Languages: turn off **Use system languages** first, then add Indonesian. The globe key (4th on
the bottom row) switches languages; in Indonesian the hint reads "Tekan lama 🎤 untuk berbicara".

## 3. Select MaterialTV as the recognizer

```sh
adb shell settings get secure voice_recognition_service          # save this value to undo
adb shell pm grant com.rampey.materialtv android.permission.RECORD_AUDIO
adb shell settings put secure voice_recognition_service com.rampey.materialtv/.AssistRecognitionService
adb shell am force-stop com.google.android.inputmethod.latin     # Gboard reads the setting when it reconnects
```

Undo: put back the saved value (Google's is
`com.google.android.tts/com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService`), then
force-stop Gboard again.

## 4. Verify

- `adb logcat -s MaterialTvDictation`: a `start` line per request (caller, language, `engine=google|whisper`,
  extra names) and the outcome. Metadata only, never audio or text. Indonesian should show `language=id-ID` on
  the relay lines.
- Offline test: cut internet but keep ADB with a non-existent Private DNS host. Read the old value first:

  ```sh
  adb shell 'settings get global private_dns_specifier'
  adb shell 'settings put global private_dns_specifier offline.invalid; settings put global private_dns_mode hostname'
  # undo:
  adb shell 'settings put global private_dns_mode opportunistic'
  adb shell 'settings put global private_dns_specifier <previous-value>'   # or: settings delete global private_dns_specifier if it was null
  ```

  Open connections stay up; confirm the fallback in `logcat` (`GRPC_ERROR 14`, `onFallback`), and for Indonesian
  "Found matching installed packs: id-ID_v3059".
- `android.speech.action.RECOGNIZE_SPEECH` can't be tested with `am start` (needs `startActivityForResult`).
  Use the developer probe instead: `tests/dictation/build.sh`, then
  `am start -n com.rampey.dictationprobe/.Probe --es wav clip.wav --es lang in` (logs under `DictationProbe`).
  Remove the probe afterwards.

## Remote mic doesn't reach Gboard / Assistant

- Secure setting `voice_interaction_service` empty (seen on the Box S; Assistant logged "PFD was not requested
  within 15 seconds"): `adb shell settings put secure voice_interaction_service com.google.android.katniss/.search.serviceapi.KatnissVoiceInteractionService`.
- Mic cuts out about 1 s after opening (`on_le_disconnect … CONNECTION_TIMEOUT`, then
  `AtvRemote.VoiceOverBle: … mic open error (code: 4)`): replace the remote's batteries; if it persists, re-pair it
  in Settings → Remotes & Accessories.
