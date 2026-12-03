# MaterialTV

A Material You–style home screen (launcher) for Android TV and Google TV.

MaterialTV is based on [0xRampey/material-tv-launcher](https://github.com/0xRampey/material-tv-launcher)
by Prudhvi Rampey, released under the Apache License 2.0. It keeps upstream's design (colours taken from the
focused app, Material 3 Expressive shapes and motion, Google Sans Flex) and adds a clock, weather, a Now Playing
card with synced lyrics, a configurable dock and a reworked screensaver. See [What changed from upstream](#what-changed-from-upstream).

The Android package id is still `com.rampey.materialtv`, unchanged from upstream, because existing installs
depend on it (an APK signed with the same key updates them in place, keeping their settings and permissions).
Only the project name differs.

## Screenshots

Home, with weather and Now Playing:

![Home: clock, date, weather with AQI, UV and humidity, the focused app's name, a Now Playing card with lyrics, and a dock of six apps](docs/images/home.png)

A focused dock tile:

![A focused dock tile with its focus ring](docs/images/focus.png)

All apps:

![The All apps page](docs/images/apps.png)

Screensaver, and the screensaver while music plays:

![Screensaver: clock, date and weather in the centre over a dimmed wallpaper](docs/images/screensaver.png)

![Screensaver in lyrics mode: bold clock top left, song title and large synced lyrics below](docs/images/screensaver-lyrics.png)

## Features

- **Dock** of six apps: apps pinned in `dock.txt` first, in that order, then your most-used apps of the last
  14 days, then other installed apps. Tiles show the app banner only (no captions). HDMI devices that name
  themselves over HDMI-CEC (for example a games console) get their own tile.
- **Colours from the focused app**: background, shape, buttons and cards are tinted from the focused app's banner
  using Google's material-color-utilities.
- **Clock** that follows the system 12/24-hour setting and changes on the minute with a short slide.
- **Weather** under the date, from Open-Meteo: temperature, condition, US air quality index, UV index, humidity
  and the time of the next rain within 12 hours. The place comes from `weather.txt` or, without it, from the
  network's public IP address. Refreshed at most every 30 minutes.
- **Now Playing card** for any app with a media session: artwork, title, artist, a progress line,
  previous / play-pause / next buttons, and time-synced lyrics from LRCLIB when available. The card shows while
  something plays, stays for one minute after a pause, and goes at once when the app ends its session.
- **All apps** page. Other home-screen apps' own "Home" entries are left out.
- **`SHOW_APPS` intent** (`com.rampey.materialtv.action.SHOW_APPS`) opens Home on the Apps page, so a remote's
  Apps button can be mapped to it with a key-remapping app.
- **Ask** opens Gemini voice when it is set up (upstream feature, needs your own OpenRouter key), otherwise the
  TV's own assistant (Google Assistant).
- **Screensaver** (*Material TV Clock*): a generated Material You–style wallpaper that changes every hour and
  stays still in between, under a dark veil. Clock, date and weather sit in the centre. While music plays it
  switches to lyrics mode: a bold clock top left and the song with large synced lyrics below.
- **Home-button takeover** on Google TV through a small accessibility service (Google TV ignores other default
  home apps). It reads no screen content.
- Home stops animating while another app is in front, and the Home background stays still to save CPU.

## Tested on

Xiaomi TV Stick 4K 2nd gen (Google TV 14). Upstream supports Android TV / Google TV on Android 12 or newer.
The APK packages ARMv7 native libraries (for the optional voice feature), so the TV must run 32-bit ARM apps.

## Requirements

To build:

- JDK 17 or newer (`javac`, `keytool` on `PATH`; set `JAVA_HOME` if you have several)
- Android SDK with platform `android-34` and build-tools `34.0.0` (`aapt2`, `d8`, `zipalign`, `apksigner`),
  located by `ANDROID_HOME`
- `python3`, `zip`, and an internet connection the first time (to fetch the pinned sherpa-onnx runtime)

To install: `adb` (Android platform-tools) and a TV with Developer options → USB debugging (or Network
debugging) turned on.

## Build

No Gradle. `build.sh` runs aapt2 → javac → d8 → zipalign → apksigner.

```sh
python3 scripts/prepare-voice.py     # once: downloads and checksums the ARMv7 sherpa-onnx/ONNX Runtime libraries into jni/lib/
export ANDROID_HOME=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-17
./build.sh
```

The APK is written to `build/material-tv-launcher.apk`, signed with the standard Android debug keystore
(`~/.android/debug.keystore`, created if missing). To sign with your own key set `KEYSTORE`, `KEYSTORE_PASS`
and `KEY_ALIAS`. `VERSION_CODE` and `VERSION_NAME` override the version. To update an installed copy, sign
with the same key that signed it.

## Install over ADB

```sh
adb connect <tv-ip>:5555
adb install -r build/material-tv-launcher.apk

# Set as Home (Android TV; Google TV also needs the accessibility service below)
adb shell cmd package set-home-activity --user 0 com.rampey.materialtv/.HomeActivity

# Now Playing card: lets the launcher see media sessions (it reads no notifications)
adb shell cmd notification allow_listener com.rampey.materialtv/com.rampey.materialtv.MediaListener

# Dock order from app usage
adb shell cmd appops set com.rampey.materialtv GET_USAGE_STATS allow

# Screensaver
adb shell settings put secure screensaver_components com.rampey.materialtv/.Screensaver
```

On Google TV the remote's Home button only reaches MaterialTV through its accessibility service
`com.rampey.materialtv/com.rampey.materialtv.HomeKeyService`. `./install.sh <tv-ip>` installs the APK, grants
notification and usage access and adds that service to any accessibility services already enabled.
`./uninstall.sh <tv-ip>` removes everything again. Both scripts come from upstream; see
[AGENTS.md](AGENTS.md#quick-start) for details and troubleshooting.

## Configuration

Two optional text files in the app's files folder, `/sdcard/Android/data/com.rampey.materialtv/files/`
(the folder exists after the launcher has run once):

- `dock.txt`: package names, one per line, pinned to the dock in that order (at most six; `#` starts a comment).
- `weather.txt`: `latitude,longitude,name` on one line, to fix the weather location instead of using the IP address.

```sh
printf 'com.netflix.ninja\ncom.google.android.youtube.tv\n' > dock.txt
adb push dock.txt /sdcard/Android/data/com.rampey.materialtv/files/dock.txt
```

Full details: [docs/configuration.md](docs/configuration.md).

## Privacy and network use

Home works without a network. With one, MaterialTV contacts:

| Service | When | What is sent |
| --- | --- | --- |
| [ipwho.is](https://ipwho.is) | Once per run, only without `weather.txt` | A plain request; the service sees your public IP address and returns its approximate location |
| [Open-Meteo](https://open-meteo.com) | At most every 30 minutes while Home or the screensaver shows weather | Latitude and longitude (4 decimals) |
| [LRCLIB](https://lrclib.net) | Once per new song | Title, artist, album and length of the playing song |
| [OpenRouter](https://openrouter.ai) (optional, upstream voice) | Only during a voice request, and only if you set a key | Recorded audio and TV context, see upstream's notes |

No accounts or API keys are needed for weather or lyrics. Nothing is sent for analytics. Details:
[docs/privacy.md](docs/privacy.md).

## Documentation

- [docs/configuration.md](docs/configuration.md): config files, intents, ADB settings
- [docs/architecture.md](docs/architecture.md): main classes and what they do
- [docs/privacy.md](docs/privacy.md): permissions and network requests
- [AGENTS.md](AGENTS.md): upstream's design rules, voice setup and troubleshooting
- [CONTRIBUTING.md](CONTRIBUTING.md)

## What changed from upstream

Starting from upstream commit `9d61f6f`:

- `SHOW_APPS` intent; Ask falls back to the TV's own assistant
- `dock.txt` pinned dock order; dock tiles without captions or equaliser
- Now Playing: previous/next buttons, LRCLIB synced lyrics, visible while playing and one minute after a pause
- 12/24-hour clock with a minute transition
- Open-Meteo weather with AQI, UV and humidity; location from `weather.txt` or IP
- All apps hides other home screens' entries
- Screensaver: centred clock, date and weather; lyrics mode; dimmed wallpaper that stays still between hourly changes
- Still Home background (it used about two-thirds of a CPU core when animated)
- Security fixes: the settings/voice-key activity is no longer exported; clean tile focus without glow spill

## Credits

- [Prudhvi Rampey](https://github.com/0xRampey), author of material-tv-launcher, on which this is built
- [material-color-utilities](https://github.com/material-foundation/material-color-utilities) (Apache 2.0)
- [Google Sans Flex](https://github.com/googlefonts/googlesans-flex) (SIL Open Font License 1.1)
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), ONNX Runtime and the Silero voice activity detector, used by the optional voice feature
- Weather and air quality by [Open-Meteo](https://open-meteo.com); lyrics by [LRCLIB](https://lrclib.net); IP location by [ipwho.is](https://ipwho.is)

## Licence

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Bundled third-party licences are in
`assets/fonts/`, `assets/licenses/` and `third_party/`. "Google", "Google Sans", "Google TV" and "Material Design"
are trademarks of Google LLC; this project is not affiliated with or endorsed by Google or by the upstream author.
