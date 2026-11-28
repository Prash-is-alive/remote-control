# Smart Remote for iOS: plan

A native SwiftUI app (Swift 6, iOS 17+) that does what the Flask backend and web app do together. The phone
talks to the TV directly. The Python code is the spec, and every behaviour below points back to the code it ports.

## 1. Project layout

```
ios/
├── PLAN.md
├── SmartRemote.xcodeproj           hand-written, uses folder references (Xcode 16+), so no xcodegen is needed
├── SmartRemote/                    the app target (SwiftUI, UI only)
│   ├── App/                        @main, scene phase handling, RemoteModel (@MainActor @Observable)
│   ├── Remote/                     main screen: top bar, status line, VOL/123/MUTE/CH, pager, bottom bar
│   ├── Controls/                   touchpad (UIKit touch view), scroll strip, d-pad, volume rocker, hold-repeat
│   ├── Sheets/                     menu, apps, inputs, numpad, keyboard+voice, YouTube, message, playback,
│   │                               sleep, TV buttons, About TV, settings, pairing, setup/discovery
│   ├── Support/                    haptics, settings (@AppStorage), toasts, theme tokens from styles.css
│   ├── Assets.xcassets             app icon rendered from frontend/assets/icons/icon.svg
│   └── Info.plist                  local network, Bonjour, microphone, speech keys (see section 5)
└── Packages/TVKit/                 Swift package: networking and protocol only, no UIKit/SwiftUI
    ├── Sources/TVKit/
    └── Tests/TVKitTests/           Swift Testing
```

Builds from the command line with `xcodebuild -project ios/SmartRemote.xcodeproj -scheme SmartRemote`.
TVKit tests run with `xcodebuild test -scheme TVKit -destination 'platform=iOS Simulator,…'`, and with
`swift test` on the Mac too, since TVKit only uses Foundation, Network and Security.

## 2. Protocol map: Python → Swift

### Transport

| Python | Swift (TVKit) | Notes |
|---|---|---|
| `websocket.create_connection(..., sslopt=CERT_NONE, suppress_origin=True)` | `protocol WebSocketTransport` + `NWWebSocket` (Network.framework, `NWProtocolWebSocket`) | No `Origin` header (the TV rejects it with "invalid origin"). `autoReplyPing = true`. |
| self-signed cert, `CERT_NONE` | `sec_protocol_options_set_verify_block` on **this connection only**. It accepts the cert only when the endpoint is the configured TV host, then pins the cert's SHA-256 on first pairing (TOFU, stored in the Keychain) | Narrower than the backend, which accepts any cert. A changed cert fails with "TV certificate changed: unpair and pair again". See question Q1. |
| `ws.ping()` idle ping / `DEAD_AFTER` | `NWWebSocket.ping()` every 5 s of silence; drop after 12 s with nothing received | Same constants: `IDLE_PING=5`, `DEAD_AFTER=12`, `CONNECT_TIMEOUT=5`, `REQUEST_TIMEOUT=6`, `PAIRING_TIMEOUT=60`. |
| `friendly_error` | `TVError` enum: `.unreachable`, `.timeout(uri)`, `.pairingDeclined`, `.pairingTimedOut`, `.tv(message)`, `.localNetworkDenied`, `.certificateChanged`, `.notPaired`, `.turningOff` | `.localNetworkDenied` comes from `NWPath.unsatisfiedReason == .localNetworkDenied`. |
| `MockWebSocket` in the tests | `MockWebSocket: WebSocketTransport` (tests only), scripted replies | Plus a loopback test against a real `NWListener` WebSocket server (ws://127.0.0.1) that drives the real `NWWebSocket`. |

Why Network.framework rather than `URLSessionWebSocketTask`: TLS trust is overridden per connection instead of
through a session-wide delegate, local-network denial is reported as its own reason, ping/pong is explicit,
and ATS does not apply to it (Apple: ATS covers URLSession, not Network.framework). URLSession is still used to
download icons; see section 5.2.

### SSAP connection (`backend/tv/connection.py` → `actor SSAPConnection`)

| Python | Swift |
|---|---|
| `REGISTRATION_MESSAGE` (handshake.py) | `Registration.message(clientKey:signed:) -> JSONValue`, copied byte-for-byte (same permissions, signature, `register_0` id) |
| signed manifest rejected → retry unsigned (drop `signatures`, merge `signed.permissions` into sorted `permissions`) | same, `signedManifest` flag kept for the connection's lifetime, reset on unpair |
| `pairingType == PROMPT` → wait 60 s | `PairingProgress` events (`.waitingForAllow`) → UI shows "Choose Allow on the TV" |
| error containing denied/reject/403 → "Pairing was declined" | same mapping |
| `registered` → save `client-key` | `KeyStore` protocol: `KeychainKeyStore` (kSecClassGenericPassword, service `SmartRemote.tv`, account = TV host, `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`) and `InMemoryKeyStore` for tests. Replaces `data/tv_client_key.json`. |
| `_pending` dict + Events | `[String: CheckedContinuation<JSONValue, Error>]`, each request has its own timeout task, ids `req_N` |
| `_subs` re-sent after every reconnect | `[String: Subscription]`, re-sent on connect; payloads go out through an `AsyncStream<SSAPEvent>` |
| `request()` retries once after a dead socket | same |
| `hold_off(20)` after `system/turnOff` | same (`turningOff` state, `releaseHold()`) |
| reader thread, `_drop` | one reader `Task` per socket; `drop(reason:)` fails every pending request and emits `.disconnected(reason)` |

All of this lives in one actor, so state changes are serialised and there are no locks. Payloads are a
`Sendable` `JSONValue` enum, decoded into typed structs where the shape is known.

### Pointer socket (`backend/tv/pointer.py` → `actor PointerSocket`)

Exact handshake: `request("com.webos.service.networkinput/getPointerInputSocket")` → `socketPath` (a full
`ws://` or `wss://` URL) → open a second WebSocket to it, also without Origin → send **text** frames:

```
type:button\nname:{NAME}\n\n
type:move\ndx:{Int}\ndy:{Int}\ndown:0\n\n
type:click\n\n
type:scroll\ndx:{Int}\ndy:{Int}\n\n
```

Opened lazily, reopened once on a send failure, closed whenever the main socket drops (its path changes
every session). A drain loop keeps receiving (the TV pings it about every 45 s and ignores input if pings go
unanswered). It has its own actor, so pointer moves never wait behind a slow SSAP request.
`PointerMessage` encoding is a pure function, unit-tested.

### Commands (`backend/tv/client.py` → `struct TVCommands` / `actor TVController`)

| Feature | SSAP URI / payload |
|---|---|
| power state | `com.webos.service.tvpower/power/getPowerState` → `state` |
| power off | `system/turnOff`, then hold off reconnects for 20 s |
| power toggle | port of `toggle_power`: hold active → wake; probe state (2 s); `Active`/`Screen Off`/`Screen Saver` → off; else close stale socket + wake |
| screen off/on | read power state first (the TV answers 500 if already in that state), then `.../turnOffScreen` / `turnOnScreen` |
| volume | `audio/setVolume {volume: 0–100}`; status from the `audio/getVolume` subscription (`volumeStatus` nested or flat; `muteStatus`/`muted`/`mute`) |
| buttons | pointer socket, names restricted to `ALLOWED_BUTTONS` (enum `RemoteButton`) |
| keyboard | `com.webos.service.ime/insertText {text, replace:0}`, `deleteCharacters {count}`, `sendEnterKey` |
| toast | `system.notifications/createToast {message}` (trimmed, ≤200 chars) |
| apps | `com.webos.applicationManager/listLaunchPoints` → id, title, icon/largeIcon, bgColor/iconColor, systemApp |
| launch | `system.launcher/launch {id, contentId?, params?}` |
| YouTube | `launch youtube.leanback.v4 params {contentTarget: "https://www.youtube.com/tv?v=ID"}` |
| foreground | `com.webos.applicationManager/getForegroundAppInfo {extraInfo:true}`, with `foreground_from` (HOME window → `com.webos.app.fullhome`) ported exactly |
| inputs | `tv/getExternalInputList` → id, label, icon, connected, appId; `tv/switchInput {inputId}` |
| About TV | port of `services/tv_info.gather`: the same 9 sources, the same lookup tables and section/row rules, errors listed |
| subscriptions | `audio/getVolume`, foreground app, power state (same 3 as `StatusHub`) |
| MAC for Wake-on-LAN | **new:** after connecting, read `com.webos.service.connectionmanager/getinfo` and fill in the MAC automatically if the user hasn't set one (wired MAC if wired is connected, else Wi-Fi) |

### Services

| Python | Swift |
|---|---|
| `services/status.py` `StatusHub` + `POWER_STATES` | `TVStatus` struct (connected, power on/screenOff/off, volume, muted, appId, appTitle, paired, sleep) plus a reducer from SSAP events. Reconnect loop: 5 s → ×2 → 30 s, every 2 s for 60 s after Wake-on-LAN, never while not paired or while turning off. **Runs only while the app is in the foreground.** |
| `services/youtube.py` | `YouTubeLink.videoID(from:)`, ported from the regexes; the tests in `tests/test_youtube.py` are ported too |
| `services/sleep_timer.py` | see section 5.4 |
| `api/live.py` clamps | the same clamps in TVKit: move ±500, scroll ±200, volume 0–100, delete 0–500 |
| live typing diff (`keyboard.js`) | `KeyboardDiff.edit(from:to:) -> (delete, insert)` on Unicode scalars, like JS `[...str]`, unit-tested |
| `wake_on_lan` | `WakeOnLAN.packet(mac:)` (6×0xFF + 16×MAC; accepts `:`/`-`/no separator; tested) + `WakeOnLANSender` (BSD socket, `SO_BROADCAST`); see section 5.3 |

## 3. Screens (native counterparts of `index.html`)

- **Remote** (main): power (red) · Inputs pill · ☰; status line (now playing dot/title, "Screen off · tap to
  wake" chip, sleep chip) which becomes the connection banner when there is a problem (same rules as
  `state/connection.js`: no banner for blips under 0.7 s, spinner, "Couldn't connect · tap to try again" after
  8 s, "Not paired · tap to pair"); VOL rocker that is also a slider (fill, rubber-band past 0/100, sends at
  most every 60 ms, ignores live status for 0.7 s after release, a haptic tick every 10 levels) · 123/colour-dots
  and MUTE · CH rocker with hold-repeat (delay 420 ms, every 130 ms, max 10 s); pager with dots, Touchpad and
  D-pad (the last page is remembered); bottom bar Back · Apps · Home.
- **Touchpad**: a UIKit view for real multi-touch. One finger moves with acceleration
  (`1 + min(dist/14, 2)`); a tap clicks; the first tap after 5 s idle only shows the pointer; two fingers
  scroll; a two-finger tap is Back. Movement is coalesced and sent once per frame (CADisplayLink capped at
  60 Hz). Touch dots. The scroll strip with a spring-back thumb and the ◀ ▶ pair sit on the **left by default**
  (left-handed), mirrored by the setting. Its gesture recognizer wins over the pager's swipe; the pages switch
  from the corner button or the dots, like the web app.
- **D-pad**: round pad with 4 sectors + OK (radius 0.18); highlight on touch-down, send on lift, a slide cancels
  it, arrows repeat while held; swiping horizontally changes page.
- **Sheets** (`.sheet` with detents, dark): Menu (a `NavigationStack` list with `.searchable`, rows pushing
  to Type on TV, YouTube link, Message on TV, Playback, Sleep timer, Screen off/on, More TV buttons, About TV,
  Settings), Apps (searchable grid, refresh, running app outlined, icons, letter fallback), Inputs (current
  highlighted, "Connected" badge), Numpad (1–9, DASH, 0, ••• extra keys List/Info/CC/Exit, colour keys).
- **Type on TV**: live mirror with `KeyboardDiff`, Enter, Clear, and **Voice** with `SFSpeechRecognizer` +
  `AVAudioEngine` (on-device if available). The result is typed and Enter is pressed, as on the web.
- **Settings**: connection state + Reconnect; **TV address** (IP, MAC, "Find TVs on this network"); pointer speed
  0.5–4 (1.5), scroll speed 0.25–3 (1), left-handed (on), natural scrolling (on), haptics (on); pairing
  (Pair with the 60 s Allow flow / Unpair with a 4 s confirm); Local Network status with an "Open Settings" button.
- **First run**: no TV set → a setup screen (discovered TVs + manual IP) → Pair.
- **Look**: colours from `styles.css` (`--bg #232325`, `--surface #48484b`, `--pad #18181a`, `--pill #0c0c0d`,
  `--accent #8b97ff`, `--power #e5483e`, colour keys, …), the same radii, SF Symbols in place of the sprite
  icons. The app is always dark, like the web app (`preferredColorScheme(.dark)`). Press-scale feedback and
  `.sensoryFeedback`/`UIImpactFeedbackGenerator` haptics on every press. Safe areas are respected, with
  `max-width 440` centred on iPad. iPhone is portrait only (Q3).

## 4. Concurrency model

- `TVKit`: `actor SSAPConnection`, `actor PointerSocket`, `actor TVController` (owns both, the reconnect loop
  and the power logic). Everything that crosses a boundary is `Sendable` (`JSONValue`, value-type models,
  `TVError`). Callbacks are replaced by `AsyncStream`s.
- App: `@MainActor @Observable final class RemoteModel` consumes the event stream and exposes `TVStatus`;
  views call `async` intents. The touchpad's per-frame sends are fire-and-forget into the pointer actor; a
  newer move never waits behind an older one, because the deltas accumulate on the main actor and one
  send is in flight at a time.
- Swift 6 language mode, `SWIFT_STRICT_CONCURRENCY=complete`, warnings treated as errors in TVKit.

## 5. iOS-specific problems

### 5.1 Local Network permission
`NSLocalNetworkUsageDescription` + `NSBonjourServices` (`_airplay._tcp`, used for discovery). iOS has no API
to read the permission, so the app infers it: the first connection or browse triggers the prompt, and an
`NWPath.unsatisfiedReason == .localNetworkDenied` (or a browser `.waiting` with `PolicyDenied`) switches the
UI to a "Local Network access is off for Smart Remote" banner with **Open Settings**. Testing the denied
state needs a real device; the simulator never asks.

### 5.2 ATS
The TV sockets use Network.framework, which ATS does not cover, so they need **no ATS exception**. The only
URLSession traffic is app/input icons from the TV (`http://<tv>:3000/...` or `https://<tv>:3001/...`).
The narrowest key that allows those is **`NSAllowsLocalNetworking = YES`** (local addresses only; per-IP
`NSExceptionDomains` do not accept IP literals). HTTPS icons use a session delegate that accepts the
self-signed cert **only when `challenge.protectionSpace.host == the TV's IP`**. Apple's docs and developer
reports disagree on whether IP literals need the key at all, so I will check it in the simulator against a
local HTTP server and report what I find.

### 5.3 Wake-on-LAN (UDP broadcast)
Since iOS 14, **sending a UDP broadcast on a real device needs the `com.apple.developer.networking.multicast`
entitlement**. The simulator works without it, so a simulator test proves nothing here. Unicast UDP only
needs the Local Network permission.
- **What you have to request:** the entitlement, from the developer.apple.com multicast request form,
  submitted by the **Account Holder of a paid Apple Developer Program team**. A free (Personal Team) account
  cannot get it or add it to a provisioning profile.
- **What works on a free account:** everything except broadcast. The app ships **without** the entitlement by
  default (otherwise a free-account build fails to sign) and includes an `.entitlements` file to enable once
  Apple grants it.
- **Fallback, always sent:** the magic packet by **unicast to the TV's last known IP**, UDP port 9 (and 7),
  plus the subnet-directed broadcast computed from the real netmask (`getifaddrs`, not the backend's /24
  guess), and 255.255.255.255. Broadcast failures (`EHOSTUNREACH`/`EACCES`) are caught and reported. Whether
  unicast wakes the TV depends on it still answering ARP in standby (Quick Start+ usually does). **Not
  verifiable without your TV.** If nothing works, the power button says so and suggests the TV's own remote
  or enabling Quick Start+.

### 5.4 Sleep timer
There is no documented SSAP call for the TV's own sleep timer. `settings/setSystemSettings` over SSAP is
reported to return 401, and I found no confirmed key name for the timer. Plan:
1. **Probe** at runtime: `settings/getSystemSettings {category:"time", keys:["sleepTimer"]}`. If the TV
   returns a value, try `settings/setSystemSettings`. If that succeeds, the timer runs **on the TV** (only
   the values the TV supports, e.g. 10/20/30/60/90/120 min, are offered) and survives the phone sleeping.
2. **Otherwise** use an in-app timer: a deadline stored in `UserDefaults`, `system/turnOff` when it ends while
   the app is open, plus a **local notification** at the deadline ("Sleep timer done: tap to turn the TV off")
   in case the app was suspended. Reopening the app within 10 minutes after the deadline turns the TV off;
   later than that it just clears the timer. The sheet says clearly: *"Keep Smart Remote open: iOS pauses
   the timer when the app is in the background."*
Step 1 is **unverified until it runs on your TV**; the fallback works everywhere.

### 5.5 Foreground / background
`scenePhase == .background` → cancel the reconnect loop and pending holds, close the pointer and SSAP sockets
cleanly (close frame), and stop speech recognition. `.active` → reconnect at once (no 5 s wait) and
re-subscribe. iOS gives no reliable background socket time, so nothing tries to stay connected.

### 5.6 Backend behaviour that does not carry over

| Backend did | On iOS |
|---|---|
| Sleep timer ran 24/7 on the Mac, phone locked or not | TV-side if the probe works, otherwise foreground timer + notification (5.4) |
| Stayed connected all the time, so status was instant when you opened the page | Connects when the app opens (about 0.5–1 s before status shows) |
| One connection and **one pairing key shared by every phone/browser**; status broadcast to all | Each iPhone pairs on its own (one Allow on the TV per phone) and has its own connection |
| One sleep timer shared by all clients | Per phone (unless TV-side) |
| WoL broadcast from a Mac with no restrictions | Needs the multicast entitlement; unicast fallback (5.3) |
| HTTP API under `/api/*` (usable from curl, scripts, other devices) | Gone. App Intents / Shortcuts could replace it later (not in scope) |
| Icon proxy + cache shared by all clients | Per-device in-memory + URLCache |
| Rotating log file, `service.sh status` | OSLog (`Logger(subsystem:)`), visible in Console.app |
| SSDP discovery (not implemented in the backend either) | Not done: M-SEARCH is multicast and needs the same entitlement, and webOS 4.1 ignores a unicast M-SEARCH. Instead: a unicast TCP scan of the subnet for port 3001, named from the UPnP description on port 1576, plus Bonjour (`_airplay._tcp`), plus manual IP |
| "Add to Home Screen", web keyboard shortcuts | Not applicable. iPad hardware-keyboard shortcuts (arrows, Enter, ⌫, H, M, ±, digits) via `.onKeyPress` if cheap |

## 6. Tests (Swift Testing, TVKit)

- `JSONValue` round-trip; request/subscribe encoding (`ssap://` prefix, payload omitted when nil).
- Registration message equals the Python one (golden JSON); the unsigned variant merges and sorts permissions.
- Handshake with `MockWebSocket`: already paired; PROMPT → registered (key saved); signed rejected →
  unsigned retry; declined; 60 s timeout (injected clock); no key → error.
- Request routing: out-of-order replies, `type:error`, `returnValue:false`, timeout leaves the connection
  usable, drop fails pending requests, resubscribe after reconnect, dead after 12 s silence.
- Pointer: message encoding, lazy open via `getPointerInputSocket`, reopen once on failure.
- WoL: packet bytes, MAC formats, invalid MAC, directed broadcast from IP + netmask.
- Key storage: `InMemoryKeyStore`; `KeychainKeyStore` save/load/delete (on the simulator).
- Ports of the Python tests: `foreground_from`, power-toggle decisions, About TV formatting, YouTube parsing,
  power-state mapping, keyboard diff, sleep-timer deadline logic.
- Loopback: the real `NWWebSocket` against an in-process `NWListener` fake TV (register, request, subscribe,
  pointer socket), over ws:// only.

## 7. Risks and what can't be verified here

1. **Everything against the real TV** (pairing prompt, wss trust, pointer socket path, icon URLs, unicast WoL,
   TV-side sleep timer) is untested until you run it on your iPhone. The simulator + fake TV cover the protocol
   logic, not LG's firmware.
2. Network.framework WebSocket + TLS with a self-signed cert and a custom verify block: works on the loopback
   ws:// test; the wss path only gets exercised against the TV.
3. Wake-on-LAN broadcast without the entitlement is blocked on devices (5.3).
4. Touchpad vs pager gesture conflict: handled by letting the touch view's recognizer win, needs a feel check
   on a device.
5. Bonjour discovery only finds TVs that advertise AirPlay; older webOS TVs need the IP typed in.
6. Local-network-denied UI can only be triggered on a real device.

## 8. Commit plan on `ios-app`

1. `ios: plan` (this file)
2. `TVKit: package, JSONValue, errors, registration manifest + tests`
3. `TVKit: WebSocket transport (Network.framework) + mock + loopback fake TV`
4. `TVKit: SSAP connection actor (pairing, requests, subscriptions, keep-alive) + tests`
5. `TVKit: pointer socket, commands, foreground/power logic + tests`
6. `TVKit: Wake-on-LAN, YouTube, About TV, keyboard diff, sleep timer + tests`
7. `App: Xcode project, Info.plist, icon, theme, RemoteModel`
8. `App: remote screen, touchpad, d-pad, volume rocker`
9. `App: sheets (menu, apps, inputs, numpad, keyboard+voice, YouTube, message, sleep, About, settings, setup)`
10. `App: scene phase, local network handling, discovery`
11. `README: iOS app section`

## 9. Decisions (answered 2026-11-28)

- **Cert pinning:** pin on first successful pairing (default). If the TV's certificate changes, Settings offers
  "Trust the TV's new certificate" (clears the pin and re-pins on the next connect), so a firmware update
  doesn't force an unpair.
- **Bundle ID:** `org.prash-is-alive.SmartRemote`.
- **Orientation:** iPhone portrait **and landscape** (landscape mirrors the web app's phone-landscape grid:
  controls in a column beside the pads, side chosen by the left-handed setting), iPad all orientations.
- **Sleep timer:** probe for a TV-side timer, verify by reading it back, otherwise the in-app fallback.

## 9a. Original questions

- **Q1. Cert pinning:** pin the TV's certificate on first pairing (safer; after a firmware update that changes
  the cert you'd have to unpair and pair again) or accept any cert from the configured IP (matches the backend)?
  *Default: pin.*
- **Q2. Bundle ID:** `io.github.prash-is-alive.SmartRemote` unless you want another one (it must be unique
  to sign for your device). The signing team stays empty for you to set.
- **Q3. Orientation:** iPhone portrait only, iPad all orientations (centred column). *Default: yes.*
- **Q4. Sleep timer:** OK with the probe-then-fallback approach in 5.4? (I'm deliberately **not** using the
  community "luna call through a TV alert" hack: it flashes a dialog on the TV and relies on undocumented
  behaviour.)
