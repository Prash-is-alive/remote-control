"""High-level LG webOS TV control: power, screen, volume, apps, inputs, keyboard, icons."""

import contextlib
import logging
import socket
import time
from types import MappingProxyType

import requests
import urllib3

from .connection import SSAPConnection
from .errors import TVError
from .pointer import PointerInput

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)  # TV icons use a self-signed cert

logger = logging.getLogger(__name__)

# States reported by com.webos.service.tvpower/power/getPowerState
SCREEN_ON_STATES = frozenset({'Active'})
SCREEN_OFF_STATES = frozenset({'Screen Off', 'Screen Saver'})


class LGWebOSTV:
    YOUTUBE_APP_ID = 'youtube.leanback.v4'
    HOME_APP_ID = 'com.webos.app.fullhome'
    FOREGROUND_URI = 'com.webos.applicationManager/getForegroundAppInfo'
    # extraInfo lists every window in front, not just the app underneath the Home screen.
    FOREGROUND_PAYLOAD = MappingProxyType({'extraInfo': True})

    POWER_OFF_GRACE = 20     # seconds the TV takes to shut down and leave the network
    POWER_PROBE_TIMEOUT = 2  # seconds to wait for a power-state answer before assuming "off"

    def __init__(self, ip, port=3001, mac=None, key_file='tv_client_key.json'):
        self.ip = ip
        self.mac = mac
        self.conn = SSAPConnection(ip, port, key_file)
        self.pointer = PointerInput(self.conn)
        self.conn.on_disconnect.append(self.pointer.close)  # its address changes every session
        self.on_wake = []        # callbacks run after a Wake-on-LAN packet is sent
        self._icon_urls = {}     # app or input id -> icon URL on the TV
        self._icon_cache = {}    # icon URL -> (bytes, content type)
        self._names = {}         # appId -> display name (apps and inputs)

    # ---------- connection and pairing ----------
    @property
    def connected(self):
        return self.conn.connected

    @property
    def paired(self):
        return bool(self.conn.client_key)

    @property
    def last_error(self):
        return self.conn.last_error

    def connect(self, quiet=False):
        return self.conn.connect(quiet)

    def pair(self):
        """Show the "Allow" prompt on the TV and wait (up to 60 s) for it to be accepted."""
        if self.connected and self.paired:
            return
        if not self.conn.connect():
            raise TVError(self.last_error or 'Pairing failed')

    def unpair(self):
        self.conn.unpair()

    def request(self, uri, payload=None, timeout=None):
        return self.conn.request(uri, payload, timeout)

    def subscribe(self, uri, callback, payload=None):
        return self.conn.subscribe(uri, callback, payload)

    # ---------- power and screen ----------
    def power_state(self, timeout=None):
        return self.request('com.webos.service.tvpower/power/getPowerState', timeout=timeout).get('state')

    @property
    def turning_off(self):
        """True for a short while after the TV was turned off."""
        return self.conn.holding

    def power_off(self):
        self.request('system/turnOff')
        # The TV keeps answering for a few seconds, then vanishes without closing the socket:
        # drop the connection now and don't reconnect until it has really gone.
        self.conn.hold_off(self.POWER_OFF_GRACE)
        self.conn.close('TV turned off')

    def wake_on_lan(self):
        if not self.mac:
            raise TVError('TV MAC address not configured (TV_MAC)')
        mac = bytes.fromhex(self.mac.replace(':', '').replace('-', ''))
        packet = b'\xff' * 6 + mac * 16
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            for addr in ('255.255.255.255', self.ip.rsplit('.', 1)[0] + '.255'):
                s.sendto(packet, (addr, 9))
        logger.info("Sent Wake-on-LAN packet to %s", self.mac)
        for callback in self.on_wake:
            callback()

    def toggle_power(self):
        """Turn off if on (or screen off), otherwise wake. Returns True if the TV is now turning on.

        Only a clear "on" answer counts as on: a TV that doesn't answer within 2 s is off or shutting
        down, and waking a TV that is already on is harmless.
        """
        if self.turning_off:  # pressed again right after turning off
            self.conn.release_hold()
            self.wake_on_lan()
            return True
        state = None
        if self.connect(quiet=True):
            with contextlib.suppress(TVError):
                state = self.power_state(timeout=self.POWER_PROBE_TIMEOUT)
        if state in SCREEN_ON_STATES | SCREEN_OFF_STATES:
            self.power_off()
            return False
        if self.connected:
            self.conn.close('TV not answering')  # stale socket from before the TV went off
        self.wake_on_lan()
        return True

    def set_screen(self, on):
        """Picture on or off (sound keeps playing while it's off).

        The TV answers "500 Application error" when asked for the state it is already in,
        so only send a request that changes something.
        """
        state = None
        with contextlib.suppress(TVError):
            state = self.power_state()
        if (on and state in SCREEN_ON_STATES) or (not on and state in SCREEN_OFF_STATES):
            return
        self.request('com.webos.service.tvpower/power/' + ('turnOnScreen' if on else 'turnOffScreen'))

    # ---------- volume, buttons and pointer ----------
    def set_volume(self, level):
        self.request('audio/setVolume', {'volume': max(0, min(100, int(level)))})

    def button(self, name):
        self.pointer.button(name)

    def pointer_move(self, dx, dy):
        self.pointer.move(dx, dy)

    def pointer_click(self):
        self.pointer.click()

    def pointer_scroll(self, dx, dy):
        self.pointer.scroll(dx, dy)

    # ---------- keyboard (the TV's focused text field) ----------
    def insert_text(self, text):
        self.request('com.webos.service.ime/insertText', {'text': text, 'replace': 0})

    def delete_chars(self, count):
        self.request('com.webos.service.ime/deleteCharacters', {'count': int(count)})

    def send_enter(self):
        self.request('com.webos.service.ime/sendEnterKey')

    def type_text(self, text, enter=True):
        self.insert_text(text)
        if enter:
            self.send_enter()

    def show_toast(self, message):
        """Show a short message in the corner of the TV screen."""
        self.request('system.notifications/createToast', {'message': message})

    # ---------- apps ----------
    def list_apps(self):
        """Installed apps in launcher order."""
        points = self.request('com.webos.applicationManager/listLaunchPoints').get('launchPoints', [])
        apps = []
        for p in points:
            if not p.get('id'):
                continue
            title = p.get('title') or p['id']
            self._icon_urls[p['id']] = p.get('icon') or p.get('largeIcon')
            self._names[p['id']] = title
            apps.append({
                'id': p['id'],
                'title': title,
                'bgColor': p.get('bgColor') or p.get('iconColor'),
                'systemApp': bool(p.get('systemApp')),
            })
        return apps

    def launch(self, app_id, content_id=None, params=None):
        payload = {'id': app_id}
        if content_id:
            payload['contentId'] = content_id
        if params:
            payload['params'] = params
        self.request('system.launcher/launch', payload)

    def play_youtube(self, video_id):
        # The YouTube TV app ignores a bare contentId; it plays a /tv?v= link passed as contentTarget.
        self.launch(self.YOUTUBE_APP_ID, params={'contentTarget': f'https://www.youtube.com/tv?v={video_id}'})

    @classmethod
    def foreground_from(cls, payload):
        """The app actually in front, from a getForegroundAppInfo payload.

        On webOS 5 the Home screen is a separate window drawn over the running app, so the plain appId
        keeps naming that app while Home is showing. A HOME-type window means the Home screen is up.
        """
        windows = payload.get('foregroundAppInfo')
        if windows is None:
            return payload.get('appId') or None
        for w in windows:
            if w.get('windowType') == '_WEBOS_WINDOW_TYPE_HOME':
                return w.get('appId') or cls.HOME_APP_ID
        return next((w.get('appId') for w in windows if w.get('appId')), None)

    def foreground_app(self):
        return self.foreground_from(self.request(self.FOREGROUND_URI, dict(self.FOREGROUND_PAYLOAD)))

    def app_name(self, app_id):
        """Display name for an appId (app or input). Loads the lists once if needed."""
        if app_id == self.HOME_APP_ID:
            return 'Home screen'
        if app_id and app_id not in self._names:
            for loader in (self.list_apps, self.list_inputs):
                with contextlib.suppress(TVError):
                    loader()
                if app_id in self._names:
                    break
        return self._names.get(app_id)

    # ---------- inputs ----------
    def list_inputs(self):
        """External inputs (HDMI, AV, ...)."""
        devices = self.request('tv/getExternalInputList').get('devices', [])
        inputs = []
        for d in devices:
            if not d.get('id'):
                continue
            label = d.get('label') or d['id']
            self._icon_urls[d['id']] = d.get('icon')
            if d.get('appId'):
                self._names[d['appId']] = label
            inputs.append({
                'id': d['id'],
                'label': label,
                'connected': bool(d.get('connected')),
                'appId': d.get('appId'),
            })
        return inputs

    def switch_input(self, input_id):
        self.request('tv/switchInput', {'inputId': input_id})

    # ---------- icons ----------
    def fetch_icon(self, item_id):
        """Download an app or input icon (served over self-signed HTTPS, which browsers refuse)."""
        url = self._icon_urls.get(item_id)
        for loader in (self.list_apps, self.list_inputs):
            if url is not None:
                break
            loader()
            url = self._icon_urls.get(item_id)
        if not url:
            raise TVError(f'No icon for {item_id}')
        if url not in self._icon_cache:
            resp = self._download(url)
            self._icon_cache[url] = (resp.content, resp.headers.get('Content-Type', 'image/png'))
        return self._icon_cache[url]

    @staticmethod
    def _download(url):
        # The TV's web server sometimes drops a request when many icons load at once: retry once.
        for attempt in range(2):
            try:
                resp = requests.get(url, verify=False, timeout=5)
                resp.raise_for_status()
                return resp
            except requests.RequestException as e:
                if attempt:
                    raise TVError(f'Could not load icon: {e}') from e
                time.sleep(0.3)
        raise AssertionError('unreachable')
