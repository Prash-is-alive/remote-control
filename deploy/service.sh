#!/bin/bash
# Run the remote as a macOS background service (a launchd agent for the logged-in user).
#
#   ./deploy/service.sh install     install and start; it then starts at every login and restarts if it crashes
#   ./deploy/service.sh uninstall   stop and remove
#   ./deploy/service.sh restart     restart (e.g. after updating the code or rebuilding dist/)
#   ./deploy/service.sh status      is it running, and is it connected to the TV
#   ./deploy/service.sh logs        follow the log
#
# The service runs gunicorn (deploy/gunicorn.conf.py), which holds a `caffeinate` assertion so the Mac
# doesn't idle sleep while it runs. Sleep with the lid closed is controlled by macOS settings.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LABEL="local.tv-remote"
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
LOG_DIR="$HOME/Library/Logs/tv-remote"
DOMAIN="gui/$(id -u)"
PY="$ROOT/.venv/bin/python"

health() { curl -s -m 3 "http://127.0.0.1:${BACKEND_PORT:-8000}/api/health"; }

ip_address() { ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null || echo localhost; }

write_plist() {
    mkdir -p "$(dirname "$PLIST")" "$LOG_DIR"
    cat > "$PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>Label</key>
    <string>$LABEL</string>
    <key>ProgramArguments</key>
    <array>
        <string>$ROOT/.venv/bin/gunicorn</string>
        <string>-c</string>
        <string>$ROOT/deploy/gunicorn.conf.py</string>
        <string>backend.wsgi:app</string>
    </array>
    <key>WorkingDirectory</key>
    <string>$ROOT</string>
    <key>EnvironmentVariables</key>
    <dict>
        <key>DEBUG</key>
        <string>0</string>
        <key>LOG_FILE</key>
        <string>$LOG_DIR/remote.log</string>
        <key>PATH</key>
        <string>$ROOT/.venv/bin:/usr/bin:/bin:/usr/sbin:/sbin</string>
    </dict>
    <key>RunAtLoad</key>
    <true/>
    <key>KeepAlive</key>
    <true/>
    <key>ThrottleInterval</key>
    <integer>10</integer>
    <key>ProcessType</key>
    <string>Interactive</string>
    <key>StandardOutPath</key>
    <string>$LOG_DIR/service.log</string>
    <key>StandardErrorPath</key>
    <string>$LOG_DIR/service.log</string>
</dict>
</plist>
EOF
    plutil -lint "$PLIST" >/dev/null
}

stop_service() {
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    for _ in $(seq 1 20); do  # bootout is asynchronous; bootstrap fails while the old job is still unloading
        launchctl print "$DOMAIN/$LABEL" >/dev/null 2>&1 || return 0
        sleep 0.5
    done
}

wait_until_up() {
    for _ in $(seq 1 20); do
        health >/dev/null && return 0
        sleep 1
    done
    echo "The service did not answer within 20 s. Check: $0 logs" >&2
    return 1
}

case "${1:-}" in
    install)
        [ -x "$PY" ] || python3 -m venv "$ROOT/.venv"
        "$PY" -m pip install -q -r "$ROOT/requirements.txt"
        for port in 8000 8080; do
            if lsof -tiTCP:$port -sTCP:LISTEN >/dev/null && ! launchctl print "$DOMAIN/$LABEL" >/dev/null 2>&1; then
                echo "Port $port is in use (development servers still running?). Stop them, then run install again." >&2
                exit 1
            fi
        done
        stop_service
        write_plist
        launchctl bootstrap "$DOMAIN" "$PLIST"
        wait_until_up
        [ -f "$ROOT/dist/index.html" ] && echo "Serving the production build (dist/)." \
            || echo "Serving frontend/ sources (run scripts/build.sh for the bundled build, then restart)."
        echo "Installed. Open on your phone: http://$(ip_address):8080/"
        ;;
    uninstall)
        stop_service
        rm -f "$PLIST"
        echo "Uninstalled. Logs are kept in $LOG_DIR"
        ;;
    restart)
        launchctl kickstart -k "$DOMAIN/$LABEL"
        wait_until_up && echo "Restarted."
        ;;
    status)
        if launchctl print "$DOMAIN/$LABEL" >/dev/null 2>&1; then
            launchctl print "$DOMAIN/$LABEL" | grep -E '^\s+(state|pid|last exit code) =' | sed 's/^\s*/  /'
            echo "  health: $(health || echo 'not answering')"
            echo "  phone:  http://$(ip_address):8080/"
        else
            echo "Not installed. Run: $0 install"
        fi
        ;;
    logs)
        touch "$LOG_DIR/remote.log"
        tail -n 50 -f "$LOG_DIR/remote.log" "$LOG_DIR/service.log"
        ;;
    *)
        sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'
        exit 1
        ;;
esac
