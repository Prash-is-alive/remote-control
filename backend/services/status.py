"""Live TV status (volume, mute, current app, power, sleep timer) pushed to every open remote.

The TV pushes changes through SSAP subscriptions; this hub keeps the latest values and
broadcasts them as JSON over each browser's /api/tv/ws socket. A background thread
reconnects to the TV when it comes back (e.g. after being turned on).
"""

import json
import logging
import threading
import time

logger = logging.getLogger(__name__)

POWER_STATES = {
    'Active': 'on',
    'Screen Off': 'screenOff',
    'Screen Saver': 'on',
    'Active Standby': 'off',
    'Suspend': 'off',
    'Power Off': 'off',
}


class _Client:
    """A browser socket. flask-sock sockets aren't safe to send on from two threads at once."""

    def __init__(self, ws):
        self.ws = ws
        self.lock = threading.Lock()

    def send(self, text):
        with self.lock:
            self.ws.send(text)


class StatusHub:
    RECONNECT_MIN = 5
    RECONNECT_MAX = 30
    WAKING_INTERVAL = 2   # after Wake-on-LAN, retry this often...
    WAKING_FOR = 60       # ...for this long, so the remote shows the TV as soon as it's up

    def __init__(self, tv, sleep_timer_remaining=lambda: None):
        self.tv = tv
        self._sleep_remaining = sleep_timer_remaining
        self._clients = {}
        self._lock = threading.Lock()
        self._started = False
        self._kick = threading.Event()
        self._waking_until = 0
        self.state = {
            'connected': False,
            'power': None,       # on | screenOff | off
            'volume': None,
            'muted': None,
            'appId': None,
            'appTitle': None,
        }
        tv.conn.on_connect.append(self._on_connect)
        tv.conn.on_disconnect.append(self._on_disconnect)
        tv.on_wake.append(self._on_wake)
        tv.subscribe('audio/getVolume', self._on_volume)
        tv.subscribe(tv.FOREGROUND_URI, self._on_app, dict(tv.FOREGROUND_PAYLOAD))
        tv.subscribe('com.webos.service.tvpower/power/getPowerState', self._on_power)

    # ---------- browser clients ----------
    def add_client(self, ws):
        client = _Client(ws)
        with self._lock:
            self._clients[id(ws)] = client
        client.send(self.snapshot_json())
        return client

    def remove_client(self, ws):
        with self._lock:
            self._clients.pop(id(ws), None)

    def snapshot(self):
        return {**self.state, 'paired': self.tv.paired, 'sleepRemaining': self._sleep_remaining()}

    def snapshot_json(self):
        return json.dumps({'type': 'status', **self.snapshot()})

    def broadcast(self):
        message = self.snapshot_json()
        with self._lock:
            clients = list(self._clients.items())
        for key, client in clients:
            try:
                client.send(message)
            except Exception:
                with self._lock:
                    self._clients.pop(key, None)

    def _update(self, **changes):
        changes = {k: v for k, v in changes.items() if self.state.get(k) != v}
        if changes:
            self.state.update(changes)
            self.broadcast()

    # ---------- TV events (run on the TV event thread) ----------
    def _on_connect(self):
        self._update(connected=True)

    def _on_disconnect(self):
        self._update(connected=False, power='off', appId=None, appTitle=None)

    def _on_volume(self, payload):
        status = payload.get('volumeStatus', payload)
        volume = status.get('volume')
        muted = status.get('muteStatus', status.get('muted', status.get('mute')))
        self._update(volume=volume, muted=bool(muted) if muted is not None else None)

    def _on_app(self, payload):
        app_id = self.tv.foreground_from(payload)  # "Home screen" when Home is drawn over an app
        self._update(appId=app_id, appTitle=self.tv.app_name(app_id) if app_id else None)

    def _on_power(self, payload):
        state = payload.get('state')
        if state:
            self._update(power=POWER_STATES.get(state, 'on'))

    # ---------- reconnect loop ----------
    def start(self):
        """Keep the TV connection alive in the background. Only reconnects once paired,
        so it never triggers pairing prompts on its own."""
        if self._started:
            return
        self._started = True
        threading.Thread(target=self._keep_connected, daemon=True, name='tv-reconnect').start()

    def _on_wake(self):
        self._waking_until = time.monotonic() + self.WAKING_FOR
        self._kick.set()

    def _keep_connected(self):
        delay = self.RECONNECT_MIN
        while True:
            if self.tv.connected:
                delay = self.RECONNECT_MIN
            elif self.tv.paired and not self.tv.turning_off:
                if self.tv.connect(quiet=True):
                    delay = self.RECONNECT_MIN
                else:
                    # Not reachable: as far as the remote is concerned the TV is off.
                    self._update(power='off')
                    delay = min(delay * 2, self.RECONNECT_MAX)
            waking = time.monotonic() < self._waking_until
            self._kick.wait(self.WAKING_INTERVAL if waking else delay)
            self._kick.clear()
