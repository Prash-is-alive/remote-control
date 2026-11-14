#!/bin/bash
# Smart Remote: starts the backend (port 8000) and the web app server (port 8080).

cd "$(dirname "$0")"
PY=.venv/bin/python
[ -x "$PY" ] || PY=python3

"$PY" -c "import flask, flask_cors, flask_sock, websocket, requests" 2>/dev/null || "$PY" -m pip install -r requirements.txt || exit 1

IP=$(ipconfig getifaddr en0 2>/dev/null || echo localhost)
echo "Open on your phone: http://$IP:8080/"
echo "Press Ctrl+C to stop both servers"

"$PY" scripts/serve_frontend.py &
WEB_PID=$!
trap 'kill $WEB_PID 2>/dev/null' EXIT
"$PY" -m backend
