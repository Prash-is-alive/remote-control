"""Settings. Each can be overridden with an environment variable, e.g. TV_IP=192.168.1.50 ./start-server.sh"""

import os

PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

TV_IP = os.environ.get('TV_IP', '192.168.1.106')
TV_PORT = int(os.environ.get('TV_PORT', 3001))          # secure websocket; newer firmware refuses ws:// on 3000
TV_MAC = os.environ.get('TV_MAC', 'ac:5a:f0:44:40:48')  # for Wake-on-LAN (power on)
TV_KEY_FILE = os.environ.get('TV_KEY_FILE', os.path.join(PROJECT_ROOT, 'data', 'tv_client_key.json'))

BACKEND_HOST = os.environ.get('BACKEND_HOST', '0.0.0.0')
BACKEND_PORT = int(os.environ.get('BACKEND_PORT', 8000))  # 5000 is taken by macOS AirPlay Receiver
DEBUG = os.environ.get('DEBUG', '1') == '1'               # development server: auto-reload on code changes

# Production (gunicorn) also serves the web app: the built bundle in dist/ when present, else the sources.
DIST_DIR = os.path.join(PROJECT_ROOT, 'dist')
FRONTEND_DIR = os.environ.get('FRONTEND_DIR') or (
    DIST_DIR if os.path.isfile(os.path.join(DIST_DIR, 'index.html')) else os.path.join(PROJECT_ROOT, 'frontend'))

# When set, logs go to this file and rotate (1 MB × 3) instead of growing without limit.
LOG_FILE = os.environ.get('LOG_FILE')
