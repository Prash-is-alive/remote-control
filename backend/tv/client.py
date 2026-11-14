"""LG webOS TV client: pairing, ssap:// requests, pointer input and Wake-on-LAN."""

import copy
import json
import logging
import os
import socket
import ssl
import threading
import time

import requests
import urllib3
import websocket

from .handshake import REGISTRATION_MESSAGE

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)  # TV icons use a self-signed cert

logger = logging.getLogger(__name__)


class TVError(Exception):
    pass


class LGWebOSTV:
    """Control LG webOS TV over its SSAP secure websocket (wss://<ip>:3001).

    First connection shows an "Allow this device?" prompt on the TV. Once accepted,
    the TV returns a client key which is saved to key_file (data/tv_client_key.json) and reused.
    Buttons (arrows, OK, back, home, menu) go over a second "pointer input" socket.
    """

    SSL_OPTS = {'cert_reqs': ssl.CERT_NONE, 'check_hostname': False}  # TV uses a self-signed cert
    PAIRING_TIMEOUT = 60

    def __init__(self, ip, port, mac=None, key_file='tv_client_key.json'):
        self.ip = ip
        self.key_file = key_file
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
        self.input_lock = threading.Lock()

    # ---------- key storage ----------
    def _load_key(self):
        try:
            with open(self.key_file) as f:
                return json.load(f).get('client_key')
        except (OSError, ValueError):
            return None

    def _save_key(self, key):
        os.makedirs(os.path.dirname(os.path.abspath(self.key_file)), exist_ok=True)
        with open(self.key_file, 'w') as f:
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
                logger.info("Paired with TV, client key saved to %s", self.key_file)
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
        """Send a raw message on the pointer input socket (opened lazily).

        Uses its own lock so pointer moves never wait behind a slow request
        (e.g. loading the app list) on the main socket.
        """
        with self.input_lock:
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

    def list_inputs(self):
        """External inputs (HDMI, AV, ...). Also caches their icon URLs for the icon proxy."""
        devices = self.request('tv/getExternalInputList').get('devices', [])
        if not hasattr(self, 'icon_urls'):
            self.icon_urls = {}
        self.icon_urls.update({d['id']: d.get('icon') for d in devices if d.get('id')})
        return [{
            'id': d['id'],
            'label': d.get('label') or d['id'],
            'connected': bool(d.get('connected')),
            'appId': d.get('appId'),
        } for d in devices if d.get('id')]

    def switch_input(self, input_id):
        return self._safe(self.request, 'tv/switchInput', {'inputId': input_id})

    def fetch_icon(self, app_id):
        """Download an app/input icon from the TV (self-signed HTTPS, so the browser can't load it directly)."""
        url = getattr(self, 'icon_urls', {}).get(app_id)
        if url is None:
            self.list_apps()
            url = self.icon_urls.get(app_id)
        if url is None:
            self.list_inputs()
            url = self.icon_urls.get(app_id)
        if not url:
            raise TVError(f'No icon for {app_id}')
        cache = self.__dict__.setdefault('icon_cache', {})
        if url in cache:
            return cache[url]
        # The TV's web server sometimes drops a request when many icons load at once: retry once
        for attempt in range(2):
            try:
                resp = requests.get(url, verify=False, timeout=5)
                resp.raise_for_status()
                break
            except requests.RequestException:
                if attempt:
                    raise
                time.sleep(0.3)
        cache[url] = (resp.content, resp.headers.get('Content-Type', 'image/png'))
        return cache[url]
