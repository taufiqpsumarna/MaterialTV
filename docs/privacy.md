# Privacy and network use

MaterialTV has no analytics, no accounts and no bundled API keys. Home, the dock and the screensaver work
offline; weather and lyrics simply do not appear without a network.

## Network requests

All requests use HTTPS with Android's `HttpURLConnection` (6 s connect and 8 s read timeouts).

### ipwho.is (location)

- **When:** only if `weather.txt` is absent or malformed; once per launcher process.
- **Request:** `https://ipwho.is/?fields=success,latitude,longitude,city`
- **Sent:** nothing beyond the request itself. The service sees the network's public IP address and returns an
  approximate latitude, longitude and city name.

### Open-Meteo (weather, air quality)

- **When:** when Home or the screensaver shows weather, at most once every 30 minutes.
- **Requests:** `api.open-meteo.com/v1/forecast` and `air-quality-api.open-meteo.com/v1/air-quality`
- **Sent:** latitude and longitude rounded to 4 decimal places, plus the fields requested (temperature,
  humidity, weather code, US AQI, UV index). No place name or device data.

### LRCLIB (lyrics)

- **When:** once for each new song shown in Now Playing or the screensaver.
- **Requests:** `lrclib.net/api/get` and, if that finds nothing, `lrclib.net/api/search`
- **Sent:** the song's title, artist, album and length, as reported by the playing app's media session. If
  nothing matches and the artist field lists several artists, each one is tried in turn.
  Answers (and misses) for the last 40 songs are kept in memory, so a song is not looked up twice; a failed
  request (no network) is not remembered.
- The User-Agent names the upstream project, as LRCLIB asks clients to identify themselves.

### OpenRouter (optional voice, from upstream)

Only when a key has been stored and Gemini has been selected as the assistant, and only during a voice request.
Upstream documents what is sent: recorded audio, installed app names, app-use ranking, foreground app, Now
Playing metadata, HDMI inputs, volume, local time and up to four recent voice exchanges. See
[AGENTS.md](../AGENTS.md#privacy). Without a key no request is made and Ask opens the TV's own assistant.

## Voice typing (speech recognizer)

Only if you select MaterialTV as the system speech recognizer over ADB ([voice-typing.md](voice-typing.md)). It
runs in its own process, `com.rampey.materialtv:speech`, and makes no network request itself.

- **Google's speech service installed** (`com.google.android.tts`, the normal case): each request, including the
  audio stream the calling app (Gboard) supplies, is passed to Google's recognizer with only the language changed
  (`in` → `id-ID`). MaterialTV does not read that audio; Google's results go back to the calling app unchanged.
  Google's service handles the audio as it does when it is the recognizer itself: its offline packs, and Google's
  servers when it is online.
- **Google's speech service missing:** on-device Whisper transcribes the request. The audio comes from the calling
  app's stream or, if it supplies none, from the microphone, recorded on the calling app's behalf. Audio is kept in
  memory for that one request only; the text goes to the calling app only. Nothing leaves the TV.

The log tag `MaterialTvDictation` records metadata only (calling app, language, engine, names of the request's
extras, timings and outcome), never audio or text.

## Permissions

| Permission / access | Used for |
| --- | --- |
| `INTERNET` | The network requests above |
| `RECORD_AUDIO` | Gemini voice requests, and voice typing when MaterialTV is the speech recognizer (granted over ADB in its setup) |
| `QUERY_ALL_PACKAGES` | Voice typing: seeing the app that calls the recognizer (Android checks that app's microphone permission) and finding Google's speech service |
| `PACKAGE_USAGE_STATS` (granted over ADB) | Ordering the dock by use; read on the TV only |
| Notification listener (granted over ADB) | Seeing active media sessions for Now Playing; notifications are not read |
| Accessibility service (granted over ADB) | Sending the Home button to MaterialTV on Google TV; screen content is not read |

## Local files

`dock.txt` and `weather.txt` in `/sdcard/Android/data/com.rampey.materialtv/files/` are read, never written,
by the launcher. The optional OpenRouter key is also stored in that folder; anyone with ADB access to the TV
can read it.
The Whisper fallback for voice typing reads its model from the `asr/` folder there, and copies MaterialTV's
bundled Silero speech detector into it the first time it runs.
