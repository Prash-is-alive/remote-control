# Smart Remote

A phone web app that controls an LG webOS TV over your home Wi-Fi.

- **Remote:** touchpad pointer with ◀ ▶ and a scroll strip (left-handed layout by default), arrow pad, VOL rocker that doubles as a slider (drag it), channel, number and color keys, playback, Back/Home
- **Live status:** what's on screen, volume and mute, screen-off state, sleep timer. Updates instantly, even when someone uses the physical remote
- **Apps and inputs:** launch any installed app, switch HDMI/AV
- **Live typing:** text appears in the TV's search box as you type; voice input too
- **YouTube links:** paste a link and it plays on the TV
- **About TV:** model, brand, serial number, firmware, hardware features, network (IP/MACs), which inputs have something plugged in, live state
- **Message on TV:** type a short message and it pops up in the corner of the TV screen
- **Screen off:** picture off, sound keeps playing (for music)
- **Sleep timer:** the backend turns the TV off after 15 min to 2 h
- **Add to Home Screen:** opens full-screen like an app

## Run it

### As a background service (production)

```bash
./scripts/build.sh              # optional: bundle and minify the web app into dist/ (needs Node)
./deploy/service.sh install     # install and start
```

The service runs [gunicorn](https://gunicorn.org/) as a macOS launch agent: it serves the web app on port 8080
(open `http://<mac-ip>:8080/` on your phone) and the API on port 8000 from one process, starts at login, restarts
itself if it crashes, and keeps the Mac from idle sleeping while it runs. It serves `dist/` when it exists,
otherwise the `frontend/` sources.

| Command | Does |
|---|---|
| `./deploy/service.sh status` | running or not, TV connection, phone address |
| `./deploy/service.sh restart` | after updating the code or rebuilding `dist/` |
| `./deploy/service.sh logs` | follow the log (`~/Library/Logs/tv-remote/`, rotated at 1 MB) |
| `./deploy/service.sh uninstall` | stop and remove the service |

For an always-on Mac, also stop it sleeping with the lid closed (System Settings → Battery/Energy, or
`sudo pmset -a disablesleep 1`) and turn on automatic login, since the service starts when you log in.

### For development

```bash
./start-server.sh
```

Starts Flask's development server (auto-reload) on port 8000 and the web app on port 8080 (stop the service
first: both use the same ports). Press Ctrl+C to stop. To run them separately:
`.venv/bin/python -m backend` and `.venv/bin/python scripts/serve_frontend.py`.

**First run only:** the remote shows "Not paired · tap to pair". Tap it (or ☰ → Settings → TV pairing → Pair) and choose Allow on the TV within 60 seconds. The pairing key is saved to `data/tv_client_key.json` and reused after restarts. After that the backend reconnects on its own whenever the TV comes back on.

**Add to Home Screen:** iPhone: Safari → Share → Add to Home Screen. Android: Chrome → ⋮ → Add to Home screen (it opens full-screen on iPhone; on Android it opens in a browser tab unless the page is served over HTTPS).

## Requirements

- macOS: allow **Local Network** access for the app you start the servers from (System Settings → Privacy & Security → Local Network). Without it every TV connection fails with "No route to host".
- TV and Mac on the same network. The TV's IP and MAC address are set in `backend/config.py`, or override them without editing code: `TV_IP=192.168.1.50 TV_MAC=aa:bb:cc:dd:ee:ff ./start-server.sh`.
- Power **on** uses Wake-on-LAN and needs "Turn on via Wi-Fi" (or "Mobile TV On") enabled in the TV's settings. Power off works without it.

## Project structure

```
remote-control/
├── backend/                     Flask API (python -m backend)
│   ├── __main__.py              development entry point (Flask dev server)
│   ├── wsgi.py                  production entry point (gunicorn): API + web app
│   ├── app.py                   app factory: CORS, blueprints, websocket
│   ├── config.py                TV IP/MAC, ports, key file (env-var overridable)
│   ├── extensions.py            shared instances: TV client, status hub, sleep timer
│   ├── api/                     HTTP + WebSocket endpoints, one module per area
│   │   ├── system.py            health, connect, status, power, screen, sleep timer
│   │   ├── remote.py            buttons, keyboard, pointer (HTTP fallbacks)
│   │   ├── media.py             apps, inputs, icons, YouTube
│   │   ├── live.py              /api/tv/ws: fast commands in, live status out
│   │   └── responses.py         JSON helpers
│   ├── services/                features built on the TV client
│   │   ├── status.py            subscribes to TV changes, broadcasts to every open remote
│   │   ├── sleep_timer.py
│   │   ├── tv_info.py           About TV: gathers model/firmware/hardware/network/inputs
│   │   └── youtube.py           video id from any YouTube link
│   └── tv/                      LG webOS protocol
│       ├── connection.py        secure websocket, pairing, request/response routing, subscriptions
│       ├── pointer.py           pointer/button input socket
│       ├── client.py            high-level commands (power, apps, inputs, keyboard, icons)
│       ├── handshake.py         LG pairing manifest (from the open-source aiowebostv library)
│       └── errors.py
├── frontend/                    static files, no build step
│   ├── index.html
│   ├── manifest.webmanifest     Add to Home Screen
│   ├── assets/icons/
│   ├── css/styles.css
│   └── js/                      ES modules
│       ├── main.js              entry point: initialises modules, wires data-* attributes
│       ├── core/                api client, config, WebSocket, settings
│       ├── state/               live TV status, connection banner
│       ├── ui/                  DOM helpers, bottom sheets, swipe pages
│       ├── controls/            buttons and press-and-hold, touchpad, arrow pad, volume
│       └── features/            one module per feature (apps, inputs, keyboard, pairing, ...)
├── deploy/                      production: gunicorn.conf.py, service.sh (macOS launch agent)
├── scripts/                     build.sh (production bundle into dist/), serve_frontend.py (development)
├── tests/                       unit tests (no TV needed); e2e/ drives the UI in headless Chrome
├── data/                        tv_client_key.json (git-ignored; keep it private)
├── start-server.sh              starts both servers
├── pyproject.toml               project metadata and lint settings
├── requirements.txt             runtime dependencies
└── requirements-dev.txt         development tools
```

## Layout

- **Main screen:** power, Inputs, ☰ menu; VOL, 123, Mute, CH; two swipeable pages (touchpad, arrow pad); Back, Apps and Home at the bottom (Apps opens the app grid in a panel).
- **☰ Menu:** every other feature is a row that opens its own panel: Type on TV, YouTube link, Message on TV, Playback, Sleep timer, Screen off, More TV buttons, About TV, Settings.

### Adding a feature

1. Backend: a method on `LGWebOSTV` (`backend/tv/client.py`) and a route in the matching `backend/api/*.py` module.
2. Frontend: a row in the Menu sheet and a `<div class="sheet" id="sheet-yourfeature">` in `frontend/index.html` (copy an existing one, including its back button), plus `frontend/js/features/yourfeature.js` with an `initYourFeature()` called from `main.js`.
3. Search: give the menu row a `data-keywords="extra words"` attribute, and any control inside the sheet `data-search="Label"` (optionally `data-keywords`). The menu search box finds them automatically and jumps to them.

## How it works

- **TV connection:** one secure WebSocket to the TV (`wss://<tv>:3001`). A reader thread matches every reply to the request waiting for it, so a request the TV ignores only fails that request (after 6 s) instead of dropping the connection. The same socket carries subscriptions: the TV pushes volume, current app and power state whenever they change.
- **Pointer and buttons:** a second "pointer input" socket the TV hands out after pairing.
- **Phone ↔ backend:** each open remote keeps one WebSocket (`/api/tv/ws`). Touchpad moves and keystrokes go out at up to 60 messages a second; live status comes back. Everything else is plain HTTP under `/api/`.
- **Icons** go through the backend because the TV serves them with a self-signed certificate.

## API

| Method | Path | Body | Does |
|---|---|---|---|
| GET | `/api/health` | | Backend and TV connection state |
| GET | `/api/tv/connect` | | Connect (first time: pairing prompt on the TV) |
| POST | `/api/tv/pair` | | Pair: shows the TV's Allow prompt, waits up to 60 s |
| POST | `/api/tv/unpair` | | Forget the TV (deletes `data/tv_client_key.json`) |
| GET | `/api/tv/status` | | Live status snapshot |
| POST | `/api/tv/power` | | Toggle power |
| POST | `/api/tv/screen` | `{"on": false}` | Screen off / on |
| GET, POST, DELETE | `/api/tv/sleep` | `{"minutes": 30}` | Read, set (0 cancels), cancel sleep timer |
| GET | `/api/tv/info` | | TV details grouped into sections (`{title, items: [[label, value]]}`) |
| POST | `/api/tv/toast` | `{"message": "Dinner's ready"}` | Show a message on the TV screen (max 200 characters) |
| POST | `/api/tv/button` | `{"name": "MUTE"}` | Press a remote button |
| POST | `/api/tv/volume` | `{"volume": 25}` | Set an exact volume (the VOL slider uses `v N` on the socket) |
| POST | `/api/tv/text` | `{"text": "...", "enter": true}` | Type into the TV's text field |
| POST | `/api/tv/keyboard` | `{"delete": 1, "insert": "a", "enter": false}` | Live-typing edit |
| POST | `/api/tv/pointer/move`, `/click`, `/scroll` | `{"dx": 5, "dy": 0}` | Pointer |
| GET | `/api/tv/apps` | | Installed apps + app on screen |
| POST | `/api/tv/apps/launch` | `{"id": "netflix"}` | Open an app |
| POST | `/api/tv/youtube` | `{"url": "https://youtu.be/..."}` | Play a YouTube video |
| GET | `/api/tv/inputs` | | HDMI/AV inputs |
| POST | `/api/tv/inputs/switch` | `{"id": "HDMI_1"}` | Switch input |
| GET | `/api/tv/icon/<id>` | | App or input icon |
| WS | `/api/tv/ws` | see `backend/api/live.py` | Fast commands + live status |

## Development

```bash
.venv/bin/python -m pip install -r requirements-dev.txt
.venv/bin/python -m unittest discover -s tests -t .   # unit tests, no TV needed
.venv/bin/ruff check backend tests scripts            # lint (settings in pyproject.toml)
node tests/e2e/ui.e2e.mjs                             # UI end-to-end in headless Chrome (servers running)
```

The tests cover request routing and timeouts against a fake TV socket, power on/off decisions, the Home-screen
detection, About TV formatting, YouTube link parsing and the sleep timer. The end-to-end test drives every screen of the
remote and intercepts all TV commands, so it never changes anything on the TV.

## Troubleshooting

| Symptom | Fix |
|---|---|
| "Backend not reachable on port 8000" | Start the servers with `./start-server.sh` |
| "No route to host" / can't connect to TV | Grant Local Network access (see Requirements), check the TV is on and `TV_IP` is right |
| "Not paired with the TV" | First run, after Unpair, or `data/tv_client_key.json` was deleted: ☰ → Settings → TV pairing → Pair, then Allow on the TV |
| Pairing says nobody pressed Allow | The prompt timed out (60 s) or the TV was off; turn it on and tap Pair again |
| Typing does nothing on the TV | Open a search box on the TV first; the TV ignores text when no field is focused |
| Old page still showing | Hard refresh, or close and reopen the tab |
| Voice input doesn't work on the phone | Browsers only allow the microphone on HTTPS pages; type instead |
| CH buttons do nothing | Your TV has no tuned channels; they only work with a TV antenna/cable signal |
