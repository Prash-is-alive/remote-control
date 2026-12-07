# Smart Remote for Android: plan

A native Kotlin + Jetpack Compose app with the same features as the iOS app. The phone talks to the TV
directly. The spec is the iOS `TVKit` package (`ios/Packages/TVKit`), which already handles every webOS quirk
found on the real TV: the pointer socket port on webOS 4.1, the icon port, waking every MAC, the pointer socket
retry, input labels, and diagnosis. Where the iOS port changed backend behaviour, it says so in
`ios/PLAN.md`. Everything below points back to the Swift file it ports.

## 1. Project layout

```
android/                            its own Gradle build: open this folder in Android Studio
├── PLAN.md
├── settings.gradle.kts, gradle/libs.versions.toml, gradlew
├── tvkit/                          pure Kotlin/JVM library: protocol and networking, no Android imports
│   ├── src/main/kotlin/…/tvkit/    port of ios/Packages/TVKit/Sources/TVKit
│   └── src/test/kotlin/            JUnit 5 + kotlinx-coroutines-test (virtual time), runs on the Mac in seconds
├── tvkit-fake/                     port of TVKitFake: the in-process fake TV (tests + "Try the demo TV")
└── app/                            Android app: Compose UI, storage, permissions, speech, alarms
    └── src/main/kotlin/…/
        ├── app/                    Application (manual DI container), MainActivity, RemoteViewModel
        ├── remote/                 main screen, status line, bars, portrait + landscape layouts
        ├── controls/               touchpad, d-pad, volume rocker, hold-repeat, pad pager
        ├── sheets/                 menu, apps, inputs, numpad, keyboard+voice, YouTube, message, playback,
        │                           sleep, TV buttons, About TV, settings, pairing, setup/discovery, diagnosis
        └── support/                theme tokens, haptics, settings (DataStore), key store, toasts
```

Keeping `tvkit` free of Android means the whole protocol suite runs as plain JVM tests (no emulator) and it maps
one-to-one onto the Swift package.

**Build:** latest stable AGP 9 (built-in Kotlin), Kotlin 2.x, Compose BOM, version catalog; exact versions are
picked when scaffolding. `compileSdk 37`, `targetSdk 37`, `minSdk 26` (Android 8.0). Build with
`./gradlew :app:assembleDebug`, test with `./gradlew test`.

**Libraries (small on purpose):** OkHttp (WebSocket + TLS + icons), kotlinx-coroutines, kotlinx-serialization-json
(`JsonElement` is the `JSONValue` counterpart), Coil 3 on the shared OkHttp client (icons), DataStore
(settings), AndroidX Lifecycle/Activity/Compose Material 3, WorkManager (sleep timer). No Hilt: one
`AppContainer` in `Application`, like the iOS app's single `RemoteModel`.

## 2. Protocol map: Swift → Kotlin

| iOS (TVKit) | Android (tvkit) | Notes |
|---|---|---|
| `JSONValue` | `kotlinx.serialization.json.JsonElement` + small helpers | Typed models where the shape is known (`Models.kt`). |
| `TVError` | `sealed class TVError : Exception` with the same cases | `LocalNetworkDenied` comes from the permission state (section 5.1), not from a socket error. |
| `WebSocketTransport` + `NWWebSocket` | `interface WebSocketTransport` + `OkHttpWebSocket` | OkHttp sends no `Origin` header (the TV rejects one). Text frames only. |
| TLS verify block + TOFU pin (`TVTrust`) | per-TV `OkHttpClient` with a custom `X509TrustManager` + `HostnameVerifier` that only accepts the configured TV host; SHA-256 of the leaf cert pinned on first successful pairing | Same "Trust the TV's new certificate" flow. A custom trust manager also skips Android 17's Certificate Transparency check, which a self-signed TV cert would fail anyway. |
| ping every 5 s of silence, dead after 12 s | OkHttp `pingInterval(5 s)` (the socket fails if a pong is missing by the next ping, so about 10 s) + the same silence watchdog | Same constants: `CONNECT_TIMEOUT=5`, `REQUEST_TIMEOUT=6`, `PAIRING_TIMEOUT=60`, hold-off 20 s after turn-off. |
| `Registration` | `Registration.message(clientKey, signed)` | Golden-JSON test against the same expected bytes as the Swift and Python tests. |
| `actor SSAPConnection` | `class SSAPConnection` confined to `Dispatchers.Default.limitedParallelism(1)`; pending map `req_N → CompletableDeferred<JsonElement>`; subscriptions re-sent on connect; events as a `SharedFlow<SSAPEvent>` | Same signed→unsigned manifest retry, PROMPT wait, declined mapping, retry once after a dead socket, `drop(reason)`. |
| `actor PointerSocket` | `class PointerSocket` | Same handshake (`getPointerInputSocket` → `socketPath`, port filled in on webOS 4.1), text messages, open ahead of the first press, reopen once on failure, closed when the main socket drops. OkHttp `send()` only queues, so a move never waits behind an SSAP request. |
| `actor TVController` | `class TVController` (owns both sockets, reconnect loop, power logic, commands, About TV, diagnosis incl. the AI/voice probe) | Reconnect 5 s → ×2 → 30 s; every 2 s for 60 s after Wake-on-LAN; never while unpaired or turning off. |
| `PairingStore` / `KeychainKeyStore` | `interface KeyStore` in tvkit; `KeystoreKeyStore` in app: client key + cert pin encrypted with an Android Keystore AES-GCM key, stored in DataStore, **excluded from backup** (`dataExtractionRules`) so it never leaves the phone, like `ThisDeviceOnly` | `InMemoryKeyStore` for tests. |
| `WakeOnLAN` | `WakeOnLAN.packet(mac)` + `DatagramSocket` sender to every MAC the TV reported | **Broadcast just works on Android** (no entitlement). Sent to 255.255.255.255, the subnet broadcast (real netmask from `NetworkInterface`), and unicast to the TV's last IP, ports 9 and 7. |
| `Discovery` (subnet scan for 3001 + UPnP name on 1576, Bonjour `_airplay._tcp`) | same scan + `NsdManager` for `_airplay._tcp` + **SSDP M-SEARCH** (allowed on Android) | SSDP finds TVs that don't advertise AirPlay; the scan stays as a fallback. A `WifiManager.MulticastLock` is held only while the scan runs. |
| `IconLoader` | Coil 3 on the TV's pinned OkHttp client; same URL/port fix-up | |
| `TVInfo`, `YouTubeLink`, `KeyboardDiff`, `SleepTimer` logic, `foreground_from`, power-toggle decisions | straight ports, same tests | `KeyboardDiff` works on code points, like the Swift version on Unicode scalars. |
| `FakeTV` (TVKitFake) | `FakeTV : WebSocketTransport` in `tvkit-fake` | Drives the demo TV and the tests. |

## 3. Screens

Same screens and behaviour as the iOS app (`ios/SmartRemote/**`): Remote (power · Inputs · ☰, status
line/connection banner, VOL rocker that is also a slider, 123/colour dots, MUTE, CH hold-repeat, Touchpad/D-pad
pager with dots, Back · Apps · Home), the sheets (Menu with search, Apps grid, Inputs with
"On screen / Plugged in / Empty", Numpad, Type on TV + Voice, YouTube, Message, Playback, Sleep timer, Screen
off/on, More TV buttons, About TV, Settings, Run diagnosis + share), first-run setup with discovery and the demo
TV, and the landscape layout (corner icons, full-height pad, side from the left-handed setting).

Compose counterparts:
- **Sheets:** `ModalBottomSheet`; the Menu keeps its own small back stack (no navigation library needed).
- **Touchpad:** `pointerInput` + `awaitEachGesture` for real multi-touch (one-finger move with the same
  acceleration `1 + min(dist/14, 2)`, tap = click, the first tap after 5 s idle only shows the pointer, two-finger
  scroll, two-finger tap = Back). Deltas are summed and sent once per frame from `withFrameNanos`.
- **Pager:** `HorizontalPager` with user swiping turned off on the touchpad page, so the pad always gets the
  gesture (same rule as iOS: switch pages with the corner button or the dots).
- **Haptics:** `View.performHapticFeedback` (`CLOCK_TICK` for every 10 volume levels, `KEYBOARD_TAP`/`CONFIRM`
  for presses). Haptic quality varies a lot between Android phones; the setting can turn it off.
- **Look:** always dark, the same colour tokens (`--bg #232325`, `--surface #48484b`, `--pad #18181a`,
  `--pill #0c0c0d`, `--accent #8b97ff`, `--power #e5483e`, …) and radii. Material Symbols instead of SF Symbols.
  Edge-to-edge (required at targetSdk 35+) with proper insets; predictive back closes sheets. Tablets get the
  centred 440 dp column.
- **Voice:** `SpeechRecognizer` (on-device when available) with partial results, `RECORD_AUDIO` asked on first use.
  The result is typed and Enter is pressed, as on iOS.
- **Hardware keyboard:** arrows, Enter, Backspace, H, M, ± and digits via `onKeyEvent` (cheap on Android).

## 4. Concurrency and lifecycle

- `TVController` lives in the `Application`'s `AppContainer` (survives rotation), exposing `StateFlow<TVStatus>`.
- `RemoteViewModel` maps it to UI state and calls suspend intents; Compose collects with
  `collectAsStateWithLifecycle`.
- `ProcessLifecycleOwner`: `ON_STOP` closes the sockets cleanly, cancels the reconnect loop and stops speech;
  `ON_START` reconnects at once and re-subscribes (same as iOS scene-phase handling).

## 5. Android-specific problems

### 5.1 Local network permission (Android 17)
Apps targeting API 37 are blocked from the LAN until the user grants **`ACCESS_LOCAL_NETWORK`** (in the Nearby
devices group). The app declares it, and on API 37+ asks for it on the setup screen with a short explanation
before the first scan or connect. A denial shows a "Local network access is off" banner with **Open settings**,
like iOS. Android 16 and older (including your Android 14 phone) grant it with `INTERNET`, so no prompt appears
there. The emulator image (API 37) is how I test the prompt and the denied state.

### 5.2 Cleartext
Android blocks cleartext by default, but the TV needs it: the pointer socket on webOS 4.1 is `ws://`, and icons
may come over `http://…:3000`. A network security config can't scope this to "any private IP", so it allows
cleartext app-wide. The app only ever talks to the TV on the LAN (no internet traffic), so this exposes nothing new.

### 5.3 Wake-on-LAN
Works fully: UDP broadcast needs no special permission (only the local network permission on API 37+). This is
the one feature that is **better than on iOS**.

### 5.4 Sleep timer
Same first step as iOS: probe the TV-side timer and keep it only if the TV confirms it. Otherwise, unlike iOS,
Android **can turn the TV off with the app closed**: an `AlarmManager.setAndAllowWhileIdle` alarm (no exact-alarm
permission; Doze can delay it by a few minutes) starts an expedited WorkManager job that connects with the stored
key and sends `system/turnOff`, then posts a notification ("TV turned off by the sleep timer"). The notification
permission is asked when the first timer starts (API 33+).
**Xiaomi caveat:** HyperOS/MIUI may hold alarms for killed apps unless Autostart is on for the app; the sleep
sheet will link to that setting if the alarm runs late.

### 5.5 Phone volume buttons
While the remote is open, the phone's volume keys change the **TV** volume (and long-press repeats), with a setting
to turn this off. iOS can't do this.

### 5.6 Xiaomi install
`adb install` on HyperOS/MIUI needs Developer options → **Install via USB** enabled (and sometimes "USB debugging
(Security settings)"). Your phone is already connected over wireless debugging.

## 6. Tests

- **tvkit (JVM, JUnit 5):** ports of every TVKit suite: `ProtocolTests`, `LogicTests`, `ConnectionTests`,
  `PointerAndStorageTests` with a `MockWebSocket`; timeouts (60 s pairing, 12 s dead, 6 s request) on virtual
  time with `runTest`. Loopback tests drive the real `OkHttpWebSocket` against OkHttp `MockWebServer` acting as
  the fake TV (register, request, subscribe, pointer socket) over `ws://`.
- **app (instrumented, few):** `KeystoreKeyStore` round-trip and backup exclusion; one Compose smoke test that opens
  the remote on the demo TV and presses a few keys.
- **On your phone:** install on the Xiaomi over the existing wireless ADB and check against the real TV. I can
  drive it with screenshots and taps; pairing needs you to press Allow on the TV.

## 7. Risks and what can't be verified here

1. Everything against the real TV (wss trust with a custom trust manager, ws:// pointer socket under the cleartext
   config, icons, WoL broadcast) is untested until it runs on the Xiaomi on your Wi-Fi. The emulator sits behind
   NAT: TCP to the TV works from it, but broadcast and discovery do not.
2. The background sleep timer depends on HyperOS not holding the alarm (5.4).
3. Touchpad feel and haptics differ between phones and need a check on yours.
4. OkHttp's pong timeout is ping-interval based (about 10 s), not the exact 12 s silence rule; the watchdog
   covers the gap.

## 8. Commit plan on `android-app` (branched from `ios-app`)

1. `android: plan` (this file)
2. `Android: Gradle project, tvkit module, JSON, errors, registration + tests`
3. `tvkit: OkHttp transport, trust/pinning, mock + MockWebServer loopback`
4. `tvkit: SSAP connection (pairing, requests, subscriptions, keep-alive) + tests`
5. `tvkit: pointer socket, controller, power, commands + tests`
6. `tvkit: Wake-on-LAN, discovery, YouTube, About TV, keyboard diff, sleep logic, diagnosis + tests`
7. `tvkit-fake: fake TV`
8. `App: manifest, theme, key store, settings, AppContainer, ViewModel, lifecycle`
9. `App: remote screen, touchpad, d-pad, volume rocker, landscape`
10. `App: sheets (menu, apps, inputs, numpad, keyboard+voice, YouTube, message, sleep, About, settings, setup, diagnosis)`
11. `App: local network permission, discovery UI, background sleep timer, volume keys`
12. `README: Android app section`

## 9. Questions (defaults in bold)

- **Q1. Application ID:** **`org.prashisalive.smartremote`** (Android IDs can't contain `-`, so this is the closest
  match to the iOS `org.prash-is-alive.SmartRemote`).
- **Q2. Phone volume keys control the TV** while the app is open: **yes**, with a setting to turn it off.
- **Q3. Background sleep timer** with an alarm + WorkManager (5.4): **yes**. The alternative is iOS behaviour
  (only while the app is open).
- **Q4. minSdk:** **26** (Android 8.0). Raising it to 29 drops a few compatibility branches but nothing visible.

## 10. Playing phone videos on the TV (DLNA)

Menu → **Play a video from this phone** works like BubbleUPnP: the phone is the media server, the TV's DLNA
renderer ("LG WebOSTV DMRplus") is the player, and the app is the controller.

| Piece | Where | What it does |
|---|---|---|
| `DlnaRenderer` | `tvkit/media` | SSDP search for `AVTransport:1`, device description, SOAP actions (SetAVTransportURI, Play, Pause, Stop, Seek `REL_TIME`, GetTransportInfo/PositionInfo/MediaInfo, GetProtocolInfo) |
| `MediaHttpServer` | `tvkit/media` | HTTP/1.1 on the phone's Wi-Fi address: `HEAD`, `GET` with `Range` (files over 2 GiB), DLNA `transferMode`/`contentFeatures` headers, unguessable paths |
| `CastSession` | `tvkit/media` | Stop → SetAVTransportURI (+DIDL-Lite) → Play → poll every second; seek/pause/stop; a log for the diagnosis |
| `CastController`, `CastService`, `LocalMedia` | `app/cast` | file picking and codec probe (MediaExtractor), `content://` source, media-playback foreground service with Wi-Fi + wake lock and a Pause/Stop notification |
| `LocalPlaybackPage` | `app/sheets` | the page: file, Play on TV, seek bar, ±10/±30 s, play/pause, stop |

What the real TV (VS43UWA2A, webOS 5.0) taught us:

- **The renderer's port changes on every TV boot** (1550 one day, not 1576), so it is always found over SSDP.
- **Stop first.** A session left open (even a failed one) keeps the player in `LG_TRANSITIONING` with only `Stop`
  allowed, and `SetAVTransportURI` answers `701 Transition not available` until it gets one.
- **Play answers only after buffering** (about 7 s for a 16 GB 4K file), so it waits 20 s and a timeout isn't fatal:
  the state poll decides. `LG_TRANSITIONING` counts as TRANSITIONING.
- The TV sends `HEAD` (Neptune/Platinum UPnP), then ranged `GET`s from its web player, including one at the end of
  the file for the MP4 index; it drops keep-alive connections, so requests use `Connection: close`.
- Only the phone that started a session may control it; SOAP from another device gets HTTP 500.
- Tested: HEVC 3840×2160 + E-AC-3 MP4 (16 GB) plays, seeks, pauses and resumes.

**Formats the TV accepts** (GetProtocolInfo, 71 entries): video containers MP4, MKV (`video/x-matroska`), AVI,
MPEG-TS/MTS, MPEG-PS, WMV/ASF, RealMedia; audio MP3, AAC (MP4/ADTS), FLAC, WAV/LPCM, WMA, OGG; images JPEG, PNG, BMP,
MPO/JPS. Not listed: MOV, WebM, 3GP. The list names containers only; codecs inside are known only once one plays.
Next formats to add are MKV and AVI (the server and session already take any MIME type; only the picker filter and
the extension mapping limit it to MP4 today).
