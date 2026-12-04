# Offline voice typing on Google TV

Voice typing in a text field uses the system's speech recognizer (secure setting `voice_recognition_service`);
Gboard TV's mic uses it (hold the remote's mic key while a text field has focus). Out of the box that is Google's
speech service (`com.google.android.tts`, `GoogleTTSRecognitionService`). Gboard TV creates the default
recognizer and passes the remote's audio as a pipe in Google's extra `com.google.recognition.extra.AUDIO_SOURCE`.
The remote's **Assistant** button is something else: it opens Google Assistant (`katniss`), which works online only.

MaterialTV's `AssistRecognitionService` can be selected as that recognizer to make **Indonesian work offline**
(see below). MaterialTV's **Ask** button is unrelated: when Gemini voice is set up it records audio itself and
sends the clip to Gemini; otherwise it opens the TV's own assistant.

Checked on a Xiaomi TV Stick 4K (2nd gen) and a Xiaomi TV Box S (3rd gen) 4K, both Google TV 14, on 2026-12-04
([devices.md](devices.md)). Other Google TV devices with the same Google speech service should behave the same
way.

## Download an offline language pack

```sh
adb shell 'am start -a com.google.recognition.action.DOWNLOAD_LANGUAGE --es android.speech.extra.LANGUAGE en-US'
```

Use `id-ID` (or another locale) in place of `en-US`. A "Download ... update" dialog opens: press D-pad **Right**
twice to focus **Download**, then **OK**.

- The dialog shows up even when the pack is already there; `logcat` then has `LPRequestClient` saying "already
  installed".
- The language-pack settings screen (`SettingsActivity`) is not exported, so ADB cannot open it.
- Sizes seen: **en-US** v3072 (about 62 MB) and **id-ID** v3059 (about 38 MB).

## What works offline

- **English works offline.** With the internet cut, the online request failed (`GRPC_ERROR 14`, `onFallback`)
  and the offline en-US pack (SODA) produced the text.
- **Indonesian works online only with Google's recognizer alone.** To add it to Gboard: Gboard Settings >
  Languages, turn off **Use system languages** first, then add Indonesian. The globe key, 4th on the bottom row,
  switches languages; in Indonesian the hint reads "Tekan lama 🎤 untuk berbicara". Gboard asks for the old
  locale code `in`, the speech service logs "Returning no LP, as MDD does not support locale: id" and falls back to
  online recognition, so an installed id-ID pack is never used. Asked with `id-ID`, the same service uses the
  installed pack offline ("Found matching installed packs: id-ID_v3059").
- **`android.speech.action.RECOGNIZE_SPEECH` can't be tested with `am start`**: the caller has to use
  `startActivityForResult`.

## Offline Indonesian through MaterialTV

MaterialTV's recognizer (process `com.rampey.materialtv:speech`) passes each request to Google's recognizer
unchanged except the language: `in` (also `in-ID`, `in_ID`) becomes `id-ID`. Google's offline packs then serve
both English and Indonesian, with live words. Google's service still decides between online and offline, as it
does when it is the recognizer itself.

Only if Google's speech service (`com.google.android.tts`) is missing or can't be started, MaterialTV answers with
on-device Whisper instead, English or Indonesian only (other languages get "language not supported"). It needs a
sherpa-onnx Whisper export, multilingual for Indonesian, pushed to
`/sdcard/Android/data/com.rampey.materialtv/files/asr/` (`whisper-encoder.onnx`, `whisper-decoder.onnx`,
`tokens.txt`); without it requests fail with "language unavailable". Measured on the stick, Whisper tiny/base is
slower and far less accurate in Indonesian than Google's pack.

```sh
adb shell settings get secure voice_recognition_service          # note it, to undo
adb shell pm grant com.rampey.materialtv android.permission.RECORD_AUDIO
adb shell settings put secure voice_recognition_service com.rampey.materialtv/.AssistRecognitionService
adb shell am force-stop com.google.android.inputmethod.latin     # Gboard reads the setting when it reconnects
```

Undo: put back the value you noted (Google's is
`com.google.android.tts/com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService`), then
force-stop Gboard again. `logcat -s MaterialTvDictation` shows metadata only: the calling app, the language, the
engine (`google` or `whisper`), the names of the request's extras and the outcome, never audio or text.
`tests/dictation/` builds a developer-only probe that streams a WAV the way Gboard does.

## Testing without internet

Point Private DNS at a name that doesn't exist. This cuts internet access but keeps ADB on the local network.
Read the current value first so you can put it back:

```sh
adb shell 'settings get global private_dns_specifier'
adb shell 'settings put global private_dns_specifier offline.invalid; settings put global private_dns_mode hostname'
```

Connections that are already open stay up, so a result can still come from online; check `logcat` for the
fallback (`GRPC_ERROR 14`, `onFallback`).

To undo, switch Private DNS back to Automatic and restore the previous specifier (the value read above):

```sh
adb shell 'settings put global private_dns_mode opportunistic'
adb shell 'settings put global private_dns_specifier <previous-value>'
```

If the value you read was `null`, remove the setting instead:

```sh
adb shell 'settings delete global private_dns_specifier'
```
