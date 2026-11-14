#!/usr/bin/env python3
"""
Smart Remote Backend - Control LG WebOS TV & Haier AC
"""

from flask import Flask, request, jsonify
from flask_cors import CORS
import copy
import json
import os
import socket
import ssl
import requests
import logging
from datetime import datetime
import websocket
import threading
import urllib3

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)  # TV icons use a self-signed cert

from lg_handshake import REGISTRATION_MESSAGE

app = Flask(__name__)
CORS(app, resources={r"/api/*": {"origins": "*"}})

# Allow all origins with custom headers
@app.after_request
def allow_cors(response):
    response.headers['Access-Control-Allow-Origin'] = '*'
    response.headers['Access-Control-Allow-Methods'] = 'GET, POST, PUT, DELETE, OPTIONS'
    response.headers['Access-Control-Allow-Headers'] = 'Content-Type, Authorization'
    return response

# Configure logging
logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(__name__)

# Configuration
TV_IP = '192.168.1.106'
TV_PORT = 3001                    # webOS secure websocket (ws:// on 3000 is refused on newer firmware)
TV_MAC = 'ac:5a:f0:44:40:48'      # used for Wake-on-LAN (power on)
TV_KEY_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'tv_client_key.json')

# Storage for states
tv_state = {
    'connected': False,
    'power': False,
    'volume': 50,
    'channel': 1,
    'app': 'unknown'
}

ac_state = {
    'logged_in': False,
    'power': False,
    'temperature': 24,
    'mode': 'cool',
    'fan_speed': 'auto',
    'sleep_mode': False,
    'eco_mode': False
}

# HaiSmart credentials
haismart_token = None
haismart_device_id = None

# ======================== TV Control ========================

class TVError(Exception):
    pass


class LGWebOSTV:
    """Control LG webOS TV over its SSAP secure websocket (wss://<ip>:3001).

    First connection shows an "Allow this device?" prompt on the TV. Once accepted,
    the TV returns a client key which is saved to tv_client_key.json and reused.
    Buttons (arrows, OK, back, home, menu) go over a second "pointer input" socket.
    """

    SSL_OPTS = {'cert_reqs': ssl.CERT_NONE, 'check_hostname': False}  # TV uses a self-signed cert
    PAIRING_TIMEOUT = 60

    def __init__(self, ip, port, mac=None):
        self.ip = ip
        self.port = port
        self.mac = mac
        self.ws = None
        self.input_ws = None
        self.message_id = 0
        self.connected = False
        self.signed_manifest = True
        self.client_key = self._load_key()
        self.last_error = None
        self.lock = threading.RLock()

    # ---------- key storage ----------
    def _load_key(self):
        try:
            with open(TV_KEY_FILE) as f:
                return json.load(f).get('client_key')
        except (OSError, ValueError):
            return None

    def _save_key(self, key):
        with open(TV_KEY_FILE, 'w') as f:
            json.dump({'client_key': key}, f)

    # ---------- low level ----------
    def _open(self, url, timeout=10):
        # suppress_origin: the TV closes the socket with "invalid origin" if an Origin header is sent
        return websocket.create_connection(url, timeout=timeout, sslopt=self.SSL_OPTS, suppress_origin=True)

    @staticmethod
    def _recv_json(ws):
        while True:
            raw = ws.recv()
            if raw:
                return json.loads(raw)

    def _registration_msg(self):
        msg = copy.deepcopy(REGISTRATION_MESSAGE)
        if not self.signed_manifest:
            manifest = msg['payload']['manifest']
            manifest.pop('signatures')
            manifest['permissions'] = sorted(
                {*manifest['permissions'], *manifest.pop('signed')['permissions']}
            )
        if self.client_key:
            msg['payload']['client-key'] = self.client_key
        return msg

    def _register(self, ws):
        ws.send(json.dumps(self._registration_msg()))
        resp = self._recv_json(ws)
        if resp.get('type') == 'error' and self.signed_manifest:
            logger.info("TV rejected signed manifest (%s), retrying unsigned", resp.get('error'))
            self.signed_manifest = False
            ws.send(json.dumps(self._registration_msg()))
            resp = self._recv_json(ws)

        if resp.get('type') == 'response' and resp.get('payload', {}).get('pairingType') == 'PROMPT':
            logger.info("Waiting for you to press 'Allow' on the TV (up to %ss)...", self.PAIRING_TIMEOUT)
            ws.settimeout(self.PAIRING_TIMEOUT)
            try:
                resp = self._recv_json(ws)
            finally:
                ws.settimeout(10)

        if resp.get('type') == 'error':
            raise TVError(f"Pairing failed: {resp.get('error')}")
        if resp.get('type') == 'registered':
            key = resp.get('payload', {}).get('client-key')
            if key and key != self.client_key:
                self.client_key = key
                self._save_key(key)
                logger.info("Paired with TV, client key saved to %s", TV_KEY_FILE)
        if not self.client_key:
            raise TVError("Pairing failed: TV did not return a client key")

    def _close(self):
        for sock in (self.input_ws, self.ws):
            try:
                if sock:
                    sock.close()
            except Exception:
                pass
        self.ws = None
        self.input_ws = None
        self.connected = False

    # ---------- public: connection ----------
    def connect(self):
        """Open the websocket and pair/authenticate. Returns True/False."""
        with self.lock:
            self._close()
            try:
                self.ws = self._open(f'wss://{self.ip}:{self.port}/')
                self._register(self.ws)
                self.connected = True
                self.last_error = None
                logger.info("Connected to TV at %s:%s", self.ip, self.port)
                return True
            except Exception as e:
                self.last_error = str(e) or e.__class__.__name__
                logger.error("Failed to connect to TV: %s", self.last_error)
                self._close()
                return False

    def disconnect(self):
        with self.lock:
            self._close()

    def request(self, uri, payload=None):
        """Send an ssap:// request and return the response payload. Raises on error."""
        with self.lock:
            for attempt in range(2):
                if not self.connected and not self.connect():
                    raise TVError(self.last_error or 'Not connected')
                try:
                    self.message_id += 1
                    msg_id = f'req_{self.message_id}'
                    msg = {'id': msg_id, 'type': 'request', 'uri': f'ssap://{uri}'}
                    if payload is not None:
                        msg['payload'] = payload
                    self.ws.send(json.dumps(msg))
                    while True:
                        resp = self._recv_json(self.ws)
                        if resp.get('id') == msg_id:
                            break
                    if resp.get('type') == 'error':
                        raise TVError(resp.get('error', 'TV returned an error'))
                    body = resp.get('payload', {})
                    if body.get('returnValue') is False:
                        raise TVError(body.get('errorText', 'TV returned an error'))
                    return body
                except (websocket.WebSocketException, OSError, ValueError) as e:
                    logger.warning("TV socket error (%s), reconnecting", e)
                    self._close()
                    if attempt:
                        raise TVError(f'Connection lost: {e}')

    def button(self, name):
        """Press a remote button (UP, DOWN, LEFT, RIGHT, ENTER, BACK, HOME, MENU, ...)."""
        self._input_send(f'type:button\nname:{name}\n\n')

    def mouse_move(self, dx, dy):
        self._input_send(f'type:move\ndx:{int(dx)}\ndy:{int(dy)}\ndown:0\n\n')

    def mouse_click(self):
        self._input_send('type:click\n\n')

    def mouse_scroll(self, dx, dy):
        self._input_send(f'type:scroll\ndx:{int(dx)}\ndy:{int(dy)}\n\n')

    def _input_send(self, message):
        """Send a raw message on the pointer input socket (opened lazily)."""
        with self.lock:
            for attempt in range(2):
                try:
                    if self.input_ws is None:
                        path = self.request('com.webos.service.networkinput/getPointerInputSocket')['socketPath']
                        self.input_ws = self._open(path)
                    self.input_ws.send(message)
                    return
                except (websocket.WebSocketException, OSError) as e:
                    logger.warning("Input socket error (%s), reopening", e)
                    try:
                        self.input_ws.close()
                    except Exception:
                        pass
                    self.input_ws = None
                    if attempt:
                        raise TVError(f'Input socket failed: {e}')

    def _safe(self, fn, *args):
        """Run a command, log failures, return True/False for the Flask routes."""
        try:
            fn(*args)
            self.last_error = None
            return True
        except Exception as e:
            self.last_error = str(e) or e.__class__.__name__
            logger.error("TV command failed: %s", self.last_error)
            return False

    # ---------- power ----------
    def wake_on_lan(self):
        if not self.mac:
            raise TVError('TV MAC address not configured')
        mac = bytes.fromhex(self.mac.replace(':', '').replace('-', ''))
        packet = b'\xff' * 6 + mac * 16
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            for addr in ('255.255.255.255', self.ip.rsplit('.', 1)[0] + '.255'):
                s.sendto(packet, (addr, 9))
        logger.info("Sent Wake-on-LAN packet to %s", self.mac)

    def is_on(self):
        """True if the TV screen is on. False if off/standby/unreachable."""
        with self.lock:
            if not self.connected and not self.connect():
                return False
            try:
                state = self.request('com.webos.service.tvpower/power/getPowerState').get('state')
                return state in (None, 'Active')
            except TVError:
                return self.connected

    def _power_toggle(self):
        if self.is_on():
            self.request('system/turnOff')
            self._close()
            return False
        self.wake_on_lan()
        return True

    def power_toggle(self):
        """Toggle power. Returns new power state (True=on), or None on failure."""
        try:
            on = self._power_toggle()
            self.last_error = None
            return on
        except Exception as e:
            self.last_error = str(e)
            logger.error("TV power toggle failed: %s", e)
            return None

    # ---------- commands ----------
    def set_volume(self, volume):
        return self._safe(self.request, 'audio/setVolume', {'volume': min(100, max(0, int(volume)))})

    def volume_up(self):
        return self._safe(self.request, 'audio/volumeUp')

    def volume_down(self):
        return self._safe(self.request, 'audio/volumeDown')

    def channel_up(self):
        return self._safe(self.request, 'tv/channelUp')

    def channel_down(self):
        return self._safe(self.request, 'tv/channelDown')

    def navigate(self, direction):
        names = {'up': 'UP', 'down': 'DOWN', 'left': 'LEFT', 'right': 'RIGHT'}
        if direction not in names:
            self.last_error = f'Unknown direction: {direction}'
            return False
        return self._safe(self.button, names[direction])

    def enter(self):
        return self._safe(self.button, 'ENTER')

    def home(self):
        return self._safe(self.button, 'HOME')

    def menu(self):
        return self._safe(self.button, 'MENU')

    def back(self):
        return self._safe(self.button, 'BACK')

    def type_text(self, text):
        """Type into the focused text field on the TV, then press Enter."""
        def _do():
            self.request('com.webos.service.ime/insertText', {'text': text, 'replace': 0})
            self.request('com.webos.service.ime/sendEnterKey')
        return self._safe(_do)

    # Friendly name -> (known app ids, title keyword) used to find the installed app
    APPS = {
        'netflix': (['netflix'], 'netflix'),
        'youtube': (['youtube.leanback.v4'], 'youtube'),
        'hotstar': (['in.startv.hotstar', 'com.jio.hotstar'], 'hotstar'),
        'primevideo': (['amazon', 'com.amazon.amazonvideo.webos'], 'prime video'),
    }

    def _resolve_app(self, name):
        ids, keyword = self.APPS.get(name, ([name], name.lower()))
        points = self.request('com.webos.applicationManager/listLaunchPoints').get('launchPoints', [])
        installed = {p.get('id'): p for p in points}
        for app_id in ids:
            if app_id in installed:
                return app_id
        for p in points:
            if keyword in (p.get('title') or '').lower():
                return p['id']
        raise TVError(f"App '{name}' is not installed on the TV")

    def launch_app(self, name):
        return self._safe(lambda: self.request('system.launcher/launch', {'id': self._resolve_app(name)}))

    def launch_app_id(self, app_id):
        return self._safe(self.request, 'system.launcher/launch', {'id': app_id})

    def list_apps(self):
        """Installed apps in the TV's launcher order. Also caches icon URLs for the icon proxy."""
        points = self.request('com.webos.applicationManager/listLaunchPoints').get('launchPoints', [])
        self.icon_urls = {p['id']: p.get('icon') or p.get('largeIcon') for p in points if p.get('id')}
        return [{
            'id': p['id'],
            'title': p.get('title') or p['id'],
            'bgColor': p.get('bgColor') or p.get('iconColor'),
            'systemApp': bool(p.get('systemApp')),
        } for p in points if p.get('id')]

    def foreground_app(self):
        try:
            return self.request('com.webos.applicationManager/getForegroundAppInfo').get('appId')
        except TVError:
            return None

    def fetch_icon(self, app_id):
        """Download an app icon from the TV (self-signed HTTPS, so the browser can't load it directly)."""
        url = getattr(self, 'icon_urls', {}).get(app_id)
        if url is None:
            self.list_apps()
            url = self.icon_urls.get(app_id)
        if not url:
            raise TVError(f'No icon for {app_id}')
        resp = requests.get(url, verify=False, timeout=5)
        resp.raise_for_status()
        return resp.content, resp.headers.get('Content-Type', 'image/png')

# ======================== AC Control ========================

class HaiSmartAC:
    """Control Haier AC via HaiSmart API"""

    def __init__(self):
        self.base_url = 'https://api.haierh.com'  # Haier API endpoint
        self.token = None
        self.device_id = None
        self.user_id = None
        self.session = requests.Session()
        self.session.headers.update({
            'User-Agent': 'HaiSmart/1.0 (Mobile)',
            'Content-Type': 'application/json'
        })

    def login(self, email, password):
        """Login to HaiSmart account"""
        try:
            # This is a placeholder - actual Haier API may differ
            payload = {
                'email': email,
                'password': password,
                'device_type': 'mobile'
            }

            response = self.session.post(
                f'{self.base_url}/v1/login',
                json=payload,
                timeout=10
            )

            if response.status_code == 200:
                data = response.json()
                self.token = data.get('token')
                self.user_id = data.get('user_id')
                self.session.headers.update({
                    'Authorization': f'Bearer {self.token}'
                })
                logger.info("Logged in to HaiSmart")
                return True
            else:
                logger.error(f"Login failed: {response.text}")
                return False

        except Exception as e:
            logger.error(f"Login error: {e}")
            return False

    def get_devices(self):
        """Fetch list of devices"""
        try:
            response = self.session.get(
                f'{self.base_url}/v1/devices',
                timeout=10
            )

            if response.status_code == 200:
                devices = response.json()
                # Find AC device
                for device in devices:
                    if device.get('device_type') == 'ac':
                        self.device_id = device.get('device_id')
                        logger.info(f"Found AC device: {self.device_id}")
                        return True
                return False
            else:
                logger.error(f"Failed to get devices: {response.text}")
                return False

        except Exception as e:
            logger.error(f"Error fetching devices: {e}")
            return False

    def send_command(self, command, value=None):
        """Send command to AC device"""
        if not self.token or not self.device_id:
            logger.error("Not authenticated or device not found")
            return False

        try:
            payload = {
                'device_id': self.device_id,
                'command': command,
            }

            if value is not None:
                payload['value'] = value

            response = self.session.post(
                f'{self.base_url}/v1/devices/control',
                json=payload,
                timeout=10
            )

            if response.status_code == 200:
                logger.info(f"Command sent: {command}={value}")
                return True
            else:
                logger.error(f"Command failed: {response.text}")
                return False

        except Exception as e:
            logger.error(f"Error sending command: {e}")
            return False

    def power_on(self):
        """Turn AC on"""
        return self.send_command('power', 'on')

    def power_off(self):
        """Turn AC off"""
        return self.send_command('power', 'off')

    def set_temperature(self, temp):
        """Set temperature"""
        temp = max(16, min(32, int(temp)))
        return self.send_command('temperature', temp)

    def set_mode(self, mode):
        """Set AC mode: cool, heat, auto, dry, fan"""
        valid_modes = ['cool', 'heat', 'auto', 'dry', 'fan']
        if mode in valid_modes:
            return self.send_command('mode', mode)
        return False

    def set_fan_speed(self, speed):
        """Set fan speed: auto, low, medium, high"""
        valid_speeds = ['auto', 'low', 'medium', 'high']
        if speed in valid_speeds:
            return self.send_command('fan_speed', speed)
        return False

    def set_sleep_mode(self, enabled):
        """Enable/disable sleep mode"""
        return self.send_command('sleep_mode', 'on' if enabled else 'off')

    def set_eco_mode(self, enabled):
        """Enable/disable eco mode"""
        return self.send_command('eco_mode', 'on' if enabled else 'off')

# ======================== Initialize Devices ========================

tv = LGWebOSTV(TV_IP, TV_PORT, TV_MAC)
ac = HaiSmartAC()

# ======================== CORS Preflight ========================

@app.before_request
def handle_preflight():
    """Handle OPTIONS requests for CORS preflight"""
    if request.method == "OPTIONS":
        response = app.make_default_options_response()
        response.headers.add("Access-Control-Allow-Origin", "*")
        response.headers.add("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
        response.headers.add("Access-Control-Allow-Headers", "Content-Type, Authorization")
        return response

# ======================== API Routes ========================

@app.route('/api/health', methods=['GET'])
def health():
    """Health check endpoint"""
    return jsonify({
        'status': 'ok',
        'timestamp': datetime.now().isoformat(),
        'tv': {'connected': tv.connected, 'paired': bool(tv.client_key)},
        'ac': {'logged_in': ac_state['logged_in']}
    })

# -------- TV Routes --------

def tv_error():
    return jsonify({'status': 'error', 'message': tv.last_error or 'TV command failed'}), 500

def tv_ok(**extra):
    return jsonify({'status': 'success', **extra})

@app.route('/api/tv/connect', methods=['GET'])
def tv_connect():
    """Connect to TV (shows a pairing prompt on the TV the first time)"""
    if tv.connected or tv.connect():
        tv_state['connected'] = True
        return jsonify({'status': 'connected'})
    tv_state['connected'] = False
    return tv_error()

@app.route('/api/tv/status', methods=['GET'])
def tv_status():
    """Get TV status"""
    tv_state['connected'] = tv.connected
    return jsonify(tv_state)

@app.route('/api/tv/power', methods=['POST'])
def tv_power():
    """Toggle TV power (off via websocket, on via Wake-on-LAN)"""
    on = tv.power_toggle()
    if on is None:
        return tv_error()
    tv_state['power'] = on
    return tv_ok(power=on)

@app.route('/api/tv/volume', methods=['POST'])
def tv_volume():
    """Set volume"""
    volume = (request.get_json(silent=True) or {}).get('volume', 50)
    if tv.set_volume(volume):
        tv_state['volume'] = volume
        return tv_ok(volume=volume)
    return tv_error()

@app.route('/api/tv/volume/up', methods=['POST'])
def tv_volume_up():
    """Increase volume"""
    if tv.volume_up():
        tv_state['volume'] = min(100, tv_state['volume'] + 1)
        return tv_ok(volume=tv_state['volume'])
    return tv_error()

@app.route('/api/tv/volume/down', methods=['POST'])
def tv_volume_down():
    """Decrease volume"""
    if tv.volume_down():
        tv_state['volume'] = max(0, tv_state['volume'] - 1)
        return tv_ok(volume=tv_state['volume'])
    return tv_error()

@app.route('/api/tv/channel/up', methods=['POST'])
def tv_channel_up():
    return tv_ok() if tv.channel_up() else tv_error()

@app.route('/api/tv/channel/down', methods=['POST'])
def tv_channel_down():
    return tv_ok() if tv.channel_down() else tv_error()

@app.route('/api/tv/navigate', methods=['POST'])
def tv_navigate():
    """Navigate (up, down, left, right)"""
    direction = (request.get_json(silent=True) or {}).get('direction')
    return tv_ok() if tv.navigate(direction) else tv_error()

@app.route('/api/tv/enter', methods=['POST'])
def tv_enter():
    return tv_ok() if tv.enter() else tv_error()

@app.route('/api/tv/home', methods=['POST'])
def tv_home():
    return tv_ok() if tv.home() else tv_error()

@app.route('/api/tv/menu', methods=['POST'])
def tv_menu():
    return tv_ok() if tv.menu() else tv_error()

@app.route('/api/tv/back', methods=['POST'])
def tv_back():
    return tv_ok() if tv.back() else tv_error()

@app.route('/api/tv/text', methods=['POST'])
def tv_text():
    """Send text to the focused input on the TV"""
    text = (request.get_json(silent=True) or {}).get('text', '')
    return tv_ok() if tv.type_text(text) else tv_error()

@app.route('/api/tv/app/launch', methods=['POST'])
def tv_launch_app():
    """Launch app by friendly name ({"app": "netflix"}) or exact TV app id ({"id": "com.zee5.app"})"""
    data = request.get_json(silent=True) or {}
    if data.get('id'):
        ok, label = tv.launch_app_id(data['id']), data['id']
    else:
        ok, label = tv.launch_app(data.get('app', '')), data.get('app', '')
    if ok:
        tv_state['app'] = label
        return tv_ok(app=label)
    return tv_error()

@app.route('/api/tv/apps', methods=['GET'])
def tv_apps():
    """List installed apps plus the app currently on screen"""
    try:
        apps = tv.list_apps()
    except Exception as e:
        tv.last_error = str(e)
        return tv_error()
    return jsonify({'status': 'success', 'apps': apps, 'foreground': tv.foreground_app()})

@app.route('/api/tv/icon/<path:app_id>', methods=['GET'])
def tv_icon(app_id):
    """Proxy an app icon from the TV"""
    try:
        data, content_type = tv.fetch_icon(app_id)
    except Exception as e:
        return jsonify({'status': 'error', 'message': str(e)}), 404
    return data, 200, {'Content-Type': content_type, 'Cache-Control': 'public, max-age=86400'}

# Remote buttons the web app may press directly
ALLOWED_BUTTONS = {
    'UP', 'DOWN', 'LEFT', 'RIGHT', 'ENTER', 'BACK', 'HOME', 'MENU', 'EXIT', 'INFO',
    'MUTE', 'VOLUMEUP', 'VOLUMEDOWN', 'CHANNELUP', 'CHANNELDOWN',
    'PLAY', 'PAUSE', 'STOP', 'REWIND', 'FASTFORWARD',
    'RED', 'GREEN', 'YELLOW', 'BLUE', 'ASTERISK', 'CC', 'DASH',
    '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
}

@app.route('/api/tv/button', methods=['POST'])
def tv_button():
    """Press any allowed remote button: {"name": "MUTE"}"""
    name = str((request.get_json(silent=True) or {}).get('name', '')).upper()
    if name not in ALLOWED_BUTTONS:
        return jsonify({'status': 'error', 'message': f'Unknown button: {name}'}), 400
    return tv_ok() if tv._safe(tv.button, name) else tv_error()

# -------- Touchpad (mouse) Routes --------

@app.route('/api/tv/mouse/move', methods=['POST'])
def tv_mouse_move():
    data = request.get_json(silent=True) or {}
    dx = max(-500, min(500, int(data.get('dx', 0))))
    dy = max(-500, min(500, int(data.get('dy', 0))))
    return tv_ok() if tv._safe(tv.mouse_move, dx, dy) else tv_error()

@app.route('/api/tv/mouse/click', methods=['POST'])
def tv_mouse_click():
    return tv_ok() if tv._safe(tv.mouse_click) else tv_error()

@app.route('/api/tv/mouse/scroll', methods=['POST'])
def tv_mouse_scroll():
    data = request.get_json(silent=True) or {}
    dx = max(-200, min(200, int(data.get('dx', 0))))
    dy = max(-200, min(200, int(data.get('dy', 0))))
    return tv_ok() if tv._safe(tv.mouse_scroll, dx, dy) else tv_error()

# -------- AC Routes --------

@app.route('/api/ac/login', methods=['POST'])
def ac_login():
    """Login to HaiSmart"""
    data = request.json
    email = data.get('email')
    password = data.get('password')

    if ac.login(email, password):
        if ac.get_devices():
            ac_state['logged_in'] = True
            return jsonify({'status': 'success'})

    return jsonify({'status': 'error', 'message': 'Login failed'}), 401

@app.route('/api/ac/status', methods=['GET'])
def ac_status():
    """Get AC status"""
    return jsonify(ac_state)

@app.route('/api/ac/power/on', methods=['POST'])
def ac_power_on():
    """Turn AC on"""
    if ac.power_on():
        ac_state['power'] = True
        return jsonify({'status': 'success', 'power': True})
    return jsonify({'status': 'error'}), 500

@app.route('/api/ac/power/off', methods=['POST'])
def ac_power_off():
    """Turn AC off"""
    if ac.power_off():
        ac_state['power'] = False
        return jsonify({'status': 'success', 'power': False})
    return jsonify({'status': 'error'}), 500

@app.route('/api/ac/temperature', methods=['POST'])
def ac_temperature():
    """Set temperature"""
    data = request.json
    temp = data.get('temperature')
    if ac.set_temperature(temp):
        ac_state['temperature'] = temp
        return jsonify({'status': 'success', 'temperature': temp})
    return jsonify({'status': 'error'}), 500

@app.route('/api/ac/mode', methods=['POST'])
def ac_mode():
    """Set AC mode"""
    data = request.json
    mode = data.get('mode')
    if ac.set_mode(mode):
        ac_state['mode'] = mode
        return jsonify({'status': 'success', 'mode': mode})
    return jsonify({'status': 'error'}), 500

@app.route('/api/ac/fan-speed', methods=['POST'])
def ac_fan_speed():
    """Set fan speed"""
    data = request.json
    speed = data.get('speed')
    if ac.set_fan_speed(speed):
        ac_state['fan_speed'] = speed
        return jsonify({'status': 'success', 'fan_speed': speed})
    return jsonify({'status': 'error'}), 500

@app.route('/api/ac/sleep-mode', methods=['POST'])
def ac_sleep_mode():
    """Toggle sleep mode"""
    data = request.json
    enabled = data.get('enabled', False)
    if ac.set_sleep_mode(enabled):
        ac_state['sleep_mode'] = enabled
        return jsonify({'status': 'success', 'sleep_mode': enabled})
    return jsonify({'status': 'error'}), 500

@app.route('/api/ac/eco-mode', methods=['POST'])
def ac_eco_mode():
    """Toggle eco mode"""
    data = request.json
    enabled = data.get('enabled', False)
    if ac.set_eco_mode(enabled):
        ac_state['eco_mode'] = enabled
        return jsonify({'status': 'success', 'eco_mode': enabled})
    return jsonify({'status': 'error'}), 500

# ======================== Main ========================

if __name__ == '__main__':
    logger.info("Starting Smart Remote Backend...")
    logger.info(f"TV: wss://{TV_IP}:{TV_PORT}")
    # No TV connect here: with debug=True Flask runs this file twice (reloader),
    # which would trigger two pairing prompts. The web app connects on page load.

    # Port 8000 (5000 is taken by macOS AirPlay Receiver)
    app.run(
        host='0.0.0.0',
        port=8000,
        debug=True,
        threaded=True
    )
