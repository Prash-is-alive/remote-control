"""Settings. Override any of them with environment variables, e.g. TV_IP=192.168.1.50 ./start-server.sh"""

import os

PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

TV_IP = os.environ.get('TV_IP', '192.168.1.106')
TV_PORT = int(os.environ.get('TV_PORT', 3001))        # webOS secure websocket (ws:// on 3000 is refused on newer firmware)
TV_MAC = os.environ.get('TV_MAC', 'ac:5a:f0:44:40:48')  # used for Wake-on-LAN (power on)
TV_KEY_FILE = os.environ.get('TV_KEY_FILE', os.path.join(PROJECT_ROOT, 'data', 'tv_client_key.json'))

BACKEND_HOST = os.environ.get('BACKEND_HOST', '0.0.0.0')
BACKEND_PORT = int(os.environ.get('BACKEND_PORT', 8000))  # 5000 is taken by macOS AirPlay Receiver
DEBUG = os.environ.get('DEBUG', '1') == '1'               # auto-reload on code changes
