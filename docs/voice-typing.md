# Offline voice typing on Google TV

Voice typing in a text field does not go through MaterialTV. It uses Google's speech service
(`com.google.android.tts`, `GoogleTTSRecognitionService`), the system's speech recognizer; Gboard TV's mic uses
it (hold the remote's mic key while a text field has focus). The remote's **Assistant** button is something
else: it opens Google Assistant (`katniss`), which works online only.

MaterialTV's **Ask** button is unrelated to both. It records audio itself (`src/com/rampey/voice/Engine.java`),
uses sherpa-onnx only for the Silero speech-end detector, and sends the clip to Gemini through OpenRouter; no
on-device speech-to-text model is shipped. Its `AssistRecognitionService` exists only because Android requires
one for an assistant app and answers every request with an error.

Checked on a Xiaomi TV Stick 4K 2nd gen (Google TV 14) on 2026-12-04. Other Google TV devices with the same
Google speech service should behave the same way.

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
- **Indonesian works online only.** To add it to Gboard: Gboard Settings > Languages, turn off **Use system
  languages** first, then add Indonesian. The globe key, 4th on the bottom row, switches languages; in
  Indonesian the hint reads "Tekan lama 🎤 untuk berbicara". Gboard asks for the old locale code `in`, the
  speech service logs "Returning no LP, as MDD does not support locale: id" and falls back to online
  recognition, so an installed id-ID pack is never used. No ADB fix is known. Offline Indonesian would need a
  different recognizer (for example Whisper through sherpa-onnx); that has not been done.
- **`android.speech.action.RECOGNIZE_SPEECH` can't be tested with `am start`**: the caller has to use
  `startActivityForResult`.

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
