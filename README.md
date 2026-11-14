# Smart Remote

A phone web app that controls an LG webOS TV over your home Wi-Fi: touchpad pointer, arrow pad, volume/channel, number and color keys, app launcher, input switching, typing and playback controls.

## Run it

```bash
./start-server.sh
```

This installs dependencies if needed, starts the backend (port 8000) and the web app (port 8080), and prints the URL to open on your phone, e.g. `http://192.168.1.108:8080/`. The phone must be on the same Wi-Fi as the Mac. Press Ctrl+C to stop both.

To run them separately: `.venv/bin/python -m backend` and `.venv/bin/python scripts/serve_frontend.py`.

**First run only:** the TV shows an "Allow this device?" prompt. Accept it. The pairing key is saved to `data/tv_client_key.json` and reused after restarts.

## Requirements

- macOS: allow **Local Network** access for the app you start the servers from (System Settings → Privacy & Security → Local Network). Without it every TV connection fails with "No route to host".
- TV and Mac on the same network. The TV's IP and MAC address are set in `backend/config.py`, or override them without editing code: `TV_IP=192.168.1.50 TV_MAC=aa:bb:cc:dd:ee:ff ./start-server.sh`.
- Power **on** uses Wake-on-LAN and needs "Turn on via Wi-Fi" (or "Mobile TV On") enabled in the TV's settings. Power off works without it.

## Project structure

```
remote-control/
├── backend/                  Flask API (run with: python -m backend)
│   ├── __main__.py           entry point
│   ├── app.py                app factory, CORS
│   ├── config.py             TV IP/MAC, ports, key file (env-var overridable)
│   ├── routes.py             HTTP endpoints under /api and the /api/tv/ws socket
│   └── tv/
│       ├── client.py         LG webOS client: pairing, ssap:// requests, pointer input, Wake-on-LAN
│       └── handshake.py      LG pairing manifest (from the open-source aiowebostv library)
├── frontend/                 the remote UI (static files, no build step)
│   ├── index.html
│   ├── css/styles.css
│   └── js/app.js
├── scripts/
│   └── serve_frontend.py     serves frontend/ on port 8080 with caching off
├── data/                     tv_client_key.json lives here (git-ignored; keep it private)
├── start-server.sh           starts both servers
└── requirements.txt
```

## How it works

- The backend keeps one secure WebSocket to the TV for commands (`ssap://...`) and a second "pointer input" socket for buttons and the mouse.
- The page sends touchpad movement over a WebSocket (`/api/tv/ws`) once per frame, so the pointer stays smooth; everything else uses plain HTTP endpoints under `/api/tv/`.
- App and input icons are fetched through the backend because the TV serves them with a self-signed certificate.

## Troubleshooting

| Symptom | Fix |
|---|---|
| "Backend not reachable on port 8000" | Start the servers with `./start-server.sh` |
| "No route to host" / can't connect to TV | Grant Local Network access (see Requirements), check the TV is on and `TV_IP` is right |
| TV asks to Allow again | `tv_client_key.json` was deleted, or the TV forgot the device; accept the prompt |
| Old page still showing | Hard refresh, or close and reopen the tab |
| Voice search doesn't work on the phone | Browsers only allow the microphone on HTTPS pages; use the text box instead |
