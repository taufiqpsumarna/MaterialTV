# Architecture

Plain Java with Android Views. No Gradle, no AndroidX, no Compose. `build.sh` compiles everything under `src/`
and `third_party/` against `android.jar` (API 34, min SDK 31) and packages the ARMv7 native libraries from
`jni/lib/` that `scripts/prepare-voice.py` downloads.

## Layout of the repository

| Path | Contents |
| --- | --- |
| `AndroidManifest.xml` | Package `com.rampey.materialtv`; activities, services, permissions |
| `src/com/rampey/materialtv/` | The launcher, screensaver and assistant |
| `src/com/rampey/voice/` | Internal voice-capture package (speech detection, turn-taking) used by Ask |
| `third_party/material-color-utilities/` | Google's colour library (vendored source) |
| `third_party/sherpa-onnx/` | Java bindings for the sherpa-onnx native runtime |
| `res/` | Vector icons, styles, accessibility and voice-interaction XML |
| `assets/fonts/` | Google Sans Flex and its licence files |
| `assets/voice/`, `assets/licenses/` | Silero voice activity model and native-runtime licences |
| `scripts/`, `*.sh` | Build, install, uninstall and assistant setup |
| `tests/` | Voice unit tests, on-device intent test, assistant-script tests |

## Main classes

### Home screen

- **`HomeActivity`**: the launcher. Builds the whole UI in code: the clock, date and weather block, the top-bar
  strip (Home, Apps, Ask, Settings), the focused app's name, the six-tile dock, the All apps grid and the Now
  Playing card. It decides the dock order (`dock.txt`, usage stats, installed apps, HDMI-CEC devices), listens to
  media sessions for Now Playing, handles the `SHOW_APPS` intent, and stops its loops in `onPause`.
- **`Palette`**: turns an app banner into a Material 3 colour scheme (quantize, score, dark Fidelity scheme)
  with material-color-utilities.
- **`ButtonGroup`**: the top-bar strip with the selected-page pill and focused-tab fill.
- **`Focus`**: shared shape sizes and the focus ring for tiles and cards.
- **`Motion`**: the Material 3 Expressive easing curves and durations used everywhere.
- **`CookieDrawable`**: the large background shape; morphs between Material shapes when focus moves.
- **`WavyProgress`**: the wavy progress line in the Now Playing card.

### Data sources

- **`Weather`**: fetches current conditions, humidity and next rain from the Open-Meteo forecast API and AQI/UV
  from its air-quality API. Location from `weather.txt`, otherwise from ipwho.is (once per process). Caches the
  result for 30 minutes; builds the coloured AQI/UV/humidity chips.
- **`Lyrics`**: looks up time-synced lyrics on LRCLIB by title, artist, album and duration (exact lookup, then
  a search where the nearest length within 3 seconds wins; each credited artist is tried separately if needed), parses LRC
  timestamps, and caches the last 40 songs in memory, including misses.
- **`MediaListener`**: an empty `NotificationListenerService`. Android only shares active media sessions with
  apps that hold notification-listener access; it reads no notifications.

### System integration

- **`HomeKeyService`**: accessibility service that sends the remote's Home button to MaterialTV and brings it
  back when the stock Google TV / Android TV home comes to the front. Reads no screen content.
- **`Screensaver`**: the `DreamService`. Shows clock, date and weather centred over a `ShapeScene` wallpaper
  under a dark veil; while music plays it moves them to the top left (clock in bold) and shows the song and its
  synced lyrics large below. A new wallpaper every hour; the text blocks shift slightly every minute.
- **`ShapeScene`**: generates the Material You–style wallpaper from a hue and a seed.
- **`TvControlActivity`**: settings entry opened by the Settings tab and for voice setup. Not exported.

### Voice (optional, from upstream)

- **`AssistService`**, **`AssistSessionService`**, **`AssistRecognitionService`**: register MaterialTV as an
  Android assistant when the user selects it.
- **`MaterialVoiceSession`**, **`VoiceOrb`**, **`VoiceStages`**, **`VoiceFocusLease`**: the assistant window,
  its animation and turn handling.
- **`VoiceAgent`**: sends recorded audio and TV context to Gemini through OpenRouter with the user's key.
- **`VoiceActions`**, **`MediaIntents`**, **`MediaResume`**: carry out the returned commands with Android
  intents and media/volume APIs.
- **`AssistantSetup`**, **`VoiceAssets`**: key storage and the bundled speech detector.
- `com.rampey.voice.*`: capture engine (`Engine`, `MicKeeper`, `Turns`, `StreamingDecoder`, ...).

Ask in `HomeActivity` uses this path only when a key is stored and MaterialTV is the selected assistant;
otherwise it sends `ACTION_ASSIST` to the TV's own assistant.

## Performance notes

- Animations run on display frames (`postOnAnimation`) and only while Home is visible.
- The Home background shape no longer rotates continuously; when it did, the launcher, SurfaceFlinger and the
  compositor used about two-thirds of a CPU core on the test stick.
- The screensaver wallpaper is still between hourly changes.
- Clock weights are prepared off the main thread so the minute change does not stutter.
