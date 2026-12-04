# Configuration

MaterialTV has no settings screen of its own for the options below. They are plain text files and Android
settings, changed over ADB.

## Files folder

Both files live in the app's external files folder:

```
/sdcard/Android/data/com.rampey.materialtv/files/
```

Android creates the folder the first time the launcher runs. Files are read with UTF-8; blank lines and lines
starting with `#` are ignored.

### dock.txt

Package names, one per line, pinned to the dock in that order.

```
# dock.txt
com.netflix.ninja
com.google.android.youtube.tv
com.spotify.tv.android
```

- At most six entries are used (the dock has six tiles). Duplicates and packages that are not installed or have
  no launch activity are skipped.
- Remaining tiles are filled by use: the most-used apps of the last 14 days (at least one minute in front),
  then other installed TV apps, most recently used first, then newest installs.
- Never added automatically: Android TV Settings, the stock Google TV home, setup and assistant helpers, the
  Play Store, System UI and screensaver apps. A package listed in `dock.txt` is shown regardless.
- HDMI devices that announce a name over HDMI-CEC replace the TV-input app's tile.
- The file is read each time Home comes to the front.

To find package names: `adb shell pm list packages`.

```sh
adb push dock.txt /sdcard/Android/data/com.rampey.materialtv/files/dock.txt
```

### weather.txt

One line, `latitude,longitude,name`. The name is shown as the place.

```
# weather.txt
51.5072,-0.1276,London
```

Without this file (or with a malformed line) the location comes from the public IP address via ipwho.is, once
per run of the launcher process. The weather is cached for 30 minutes, so a new `weather.txt` takes effect at
the next refresh or after the launcher restarts (`adb shell am force-stop com.rampey.materialtv`).

```sh
adb push weather.txt /sdcard/Android/data/com.rampey.materialtv/files/weather.txt
```

## Intents

| Action | Effect |
| --- | --- |
| `com.rampey.materialtv.action.SHOW_APPS` | Opens Home on the All apps page |

Test it with:

```sh
adb shell am start -a com.rampey.materialtv.action.SHOW_APPS
```

This is meant for a remote's Apps button: some firmware only sends that key to its own Settings app, so a
key-remapping app has to send this intent instead.

## Android settings

| What | Command |
| --- | --- |
| Default Home (Android TV) | `adb shell cmd package set-home-activity --user 0 com.rampey.materialtv/.HomeActivity` |
| Home button on Google TV | add `com.rampey.materialtv/com.rampey.materialtv.HomeKeyService` to `enabled_accessibility_services` (`install.sh` does this without removing other services) |
| Now Playing | `adb shell cmd notification allow_listener com.rampey.materialtv/com.rampey.materialtv.MediaListener` |
| Dock by usage | `adb shell cmd appops set com.rampey.materialtv GET_USAGE_STATS allow` |
| Screensaver | `adb shell settings put secure screensaver_components com.rampey.materialtv/.Screensaver` |
| Voice typing recognizer (optional) | `adb shell settings put secure voice_recognition_service com.rampey.materialtv/.AssistRecognitionService` (also grant `RECORD_AUDIO`; steps and undo in [voice-typing.md](voice-typing.md)) |

Without notification access the Now Playing card does not appear. Without usage access the dock fills from
`dock.txt` and installed apps only.

The clock follows the TV's 12/24-hour setting (Settings → System → Date & time).

## Voice (optional, from upstream)

Ask uses Gemini through OpenRouter only when a key has been set and MaterialTV is the selected assistant;
otherwise it opens the TV's own assistant. Setup (`install-voice.sh`, `assistant.sh`) is described in
[AGENTS.md](../AGENTS.md#gemini-voice-preview).

## Voice typing (optional)

Selecting MaterialTV as the system speech recognizer (row above) lets Gboard's voice typing use Google's offline
Indonesian pack; [voice-typing.md](voice-typing.md) has the full setup. The on-device Whisper fallback, used only
when Google's speech service is missing, reads its model from `asr/` in the files folder.
