# Smart Remote

A phone web app that controls an LG webOS TV over your home Wi-Fi: touchpad pointer, arrow pad, volume/channel, number and color keys, app launcher, input switching, typing and playback controls.

## Run it

```bash
./start-server.sh
```

This installs dependencies if needed, starts the backend (port 8000) and the web app (port 8080), and prints the URL to open on your phone, e.g. `http://192.168.1.108:8080/smart-remote-updated.html`. The phone must be on the same Wi-Fi as the Mac. Press Ctrl+C to stop both.

**First run only:** the TV shows an "Allow this device?" prompt. Accept it. The pairing key is saved to `tv_client_key.json` and reused after restarts.

## Requirements

- macOS: allow **Local Network** access for the app you start the servers from (System Settings → Privacy & Security → Local Network). Without it every TV connection fails with "No route to host".
- TV and Mac on the same network. The TV's IP and MAC address are set at the top of `backend.py` (`TV_IP`, `TV_MAC`).
- Power **on** uses Wake-on-LAN and needs "Turn on via Wi-Fi" (or "Mobile TV On") enabled in the TV's settings. Power off works without it.

## Files

| File | What it does |
|---|---|
| `smart-remote-updated.html` | The remote UI (single page, no build step) |
| `backend.py` | Flask server that talks to the TV over `wss://<tv>:3001` |
| `lg_handshake.py` | LG pairing manifest (from the open-source aiowebostv library) |
| `serve.py` | Serves the UI on port 8080 with caching off, so phones always get the latest page |
| `start-server.sh` | Starts both servers |
| `tv_client_key.json` | Your TV pairing key (created on first pair, git-ignored; keep it private) |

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
