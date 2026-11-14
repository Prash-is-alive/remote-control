"""Low-level SSAP connection to an LG webOS TV.

One secure WebSocket (wss://<tv>:3001). A background reader thread receives every
message and routes it to whichever request is waiting for that id, or to a
subscription callback. That means:

* a request the TV never answers only fails that request (TVTimeout), instead of
  tearing down the connection;
* the TV can push updates (volume, current app, power state) at any time.
"""

import contextlib
import copy
import itertools
import json
import logging
import os
import ssl
import threading
import time
from concurrent.futures import ThreadPoolExecutor

import websocket

from .errors import TVError, TVTimeout
from .handshake import REGISTRATION_MESSAGE

logger = logging.getLogger(__name__)

SSL_OPTS = {'cert_reqs': ssl.CERT_NONE, 'check_hostname': False}  # the TV uses a self-signed cert
TV_UNREACHABLE = 'The TV is off or not reachable'


def friendly_error(exc):
    """A readable message for low-level network errors ("[Errno 64] Host is down", timeouts,
    refused connections). Other errors, such as pairing errors from the TV, are kept as they are."""
    if isinstance(exc, TVError):
        return str(exc)
    if isinstance(exc, OSError | websocket.WebSocketException):
        return TV_UNREACHABLE
    return str(exc) or exc.__class__.__name__


def open_socket(url, timeout=5):
    """Open a websocket to the TV. No Origin header: the TV rejects it with "invalid origin"."""
    return websocket.create_connection(url, timeout=timeout, sslopt=SSL_OPTS, suppress_origin=True)


class SSAPConnection:
    CONNECT_TIMEOUT = 5
    PAIRING_TIMEOUT = 60   # time to press "Allow" on the TV
    REQUEST_TIMEOUT = 6
    # A TV that powers off just vanishes from the network without closing the socket, so silence
    # is the only signal. Ping when idle; a socket that stays silent (not even a pong) is dead.
    IDLE_PING = 5          # ping the TV after this many quiet seconds
    DEAD_AFTER = 12        # give up on the socket after this many silent seconds

    def __init__(self, ip, port, key_file):
        self.ip = ip
        self.port = port
        self.key_file = key_file
        self.client_key = self._load_key()
        self.signed_manifest = True
        self.connected = False
        self.last_error = None
        self.on_connect = []     # callbacks run (in the event thread) after every (re)connect
        self.on_disconnect = []  # callbacks run (in the event thread) when the socket drops

        self._ws = None
        self._hold_until = 0     # monotonic time before which connect() refuses (TV shutting down)
        self._ids = itertools.count(1)
        self._pending = {}       # request id -> [Event, response]
        self._subs = {}          # subscription id -> (uri, payload, callback)
        self._send_lock = threading.Lock()
        self._connect_lock = threading.Lock()
        # Callbacks run on one worker thread, in order, never on the reader thread,
        # so a callback may itself make requests without deadlocking.
        self._events = ThreadPoolExecutor(max_workers=1, thread_name_prefix='tv-events')

    # ---------- pairing key ----------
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

    # ---------- connect and pair ----------
    def connect(self, quiet=False):
        """Connect and authenticate. Returns True/False. First time: shows the pairing prompt."""
        with self._connect_lock:
            if self.connected:
                return True
            if time.monotonic() < self._hold_until:
                self.last_error = 'The TV is turning off'
                return False
            ws = None
            try:
                ws = open_socket(f'wss://{self.ip}:{self.port}/', self.CONNECT_TIMEOUT)
                self._register(ws)
                ws.settimeout(self.IDLE_PING)
            except Exception as e:
                self.last_error = friendly_error(e)
                (logger.debug if quiet else logger.warning)("Could not connect to TV: %s", e)
                if ws:
                    ws.abort()
                return False
            self._ws = ws
            self.connected = True
            self.last_error = None
            threading.Thread(target=self._read_loop, args=(ws,), daemon=True, name='tv-reader').start()

        logger.info("Connected to TV at %s:%s", self.ip, self.port)
        for sid, (uri, payload, _) in list(self._subs.items()):
            self._send_subscribe(sid, uri, payload)
        self._fire(self.on_connect)
        return True

    def close(self, reason='closed'):
        if self._ws:
            self._drop(self._ws, reason)

    def unpair(self):
        """Forget this remote: drop the connection and delete the pairing key.
        The next connect shows the "Allow" prompt on the TV again."""
        self.close('unpaired')
        self.client_key = None
        self.signed_manifest = True
        with contextlib.suppress(FileNotFoundError):
            os.remove(self.key_file)
        logger.info("Unpaired: removed %s", self.key_file)

    def hold_off(self, seconds):
        """Refuse to reconnect for a while. A TV that is shutting down stays reachable for several
        seconds after turnOff, and a connection made then would just go stale."""
        self._hold_until = time.monotonic() + seconds

    def release_hold(self):
        self._hold_until = 0

    @property
    def holding(self):
        return time.monotonic() < self._hold_until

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

    @staticmethod
    def _recv_json(ws):
        while True:
            raw = ws.recv()
            if raw:
                return json.loads(raw)

    def _register(self, ws):
        """Pairing handshake (runs before the reader thread starts)."""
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
            except websocket.WebSocketTimeoutException as e:
                raise TVError(f"Nobody pressed Allow on the TV within {self.PAIRING_TIMEOUT} seconds") from e

        if resp.get('type') == 'error':
            error = str(resp.get('error') or '')
            if 'denied' in error.lower() or 'reject' in error.lower() or '403' in error:
                raise TVError('Pairing was declined on the TV')
            raise TVError(f"Pairing failed: {error}")
        if resp.get('type') == 'registered':
            key = resp.get('payload', {}).get('client-key')
            if key and key != self.client_key:
                self.client_key = key
                self._save_key(key)
                logger.info("Paired with TV, client key saved to %s", self.key_file)
        if not self.client_key:
            raise TVError("Pairing failed: TV did not return a client key")

    # ---------- reader ----------
    def _read_loop(self, ws):
        last_rx = time.monotonic()
        reason = 'TV closed the connection'
        try:
            while True:
                try:
                    opcode, data = ws.recv_data(control_frame=True)
                except websocket.WebSocketTimeoutException:
                    if time.monotonic() - last_rx > self.DEAD_AFTER:
                        reason = TV_UNREACHABLE
                        break
                    with self._send_lock:
                        ws.ping()
                    continue
                last_rx = time.monotonic()
                if opcode == websocket.ABNF.OPCODE_CLOSE:
                    break
                if opcode != websocket.ABNF.OPCODE_TEXT:
                    continue
                try:
                    msg = json.loads(data)
                except ValueError:
                    continue
                self._dispatch(msg)
        except Exception as e:
            logger.info("TV socket closed: %s", e)
            reason = friendly_error(e)
        self._drop(ws, reason)

    def _dispatch(self, msg):
        mid = msg.get('id')
        slot = self._pending.get(mid)
        if slot is not None:
            slot[1] = msg
            slot[0].set()
            return
        sub = self._subs.get(mid)
        if sub is None:
            return
        payload = msg.get('payload') or {}
        if msg.get('type') == 'error' or payload.get('returnValue') is False:
            logger.warning("Subscription to %s failed: %s", sub[0], msg.get('error') or payload.get('errorText'))
            return
        self._events.submit(self._safe_call, sub[2], payload)

    def _drop(self, ws, reason):
        if self._ws is not ws:
            return  # already replaced by a newer connection
        self._ws = None
        self.connected = False
        self.last_error = reason
        with contextlib.suppress(Exception):
            ws.abort()
        for slot in list(self._pending.values()):
            slot[0].set()  # wake waiting requests; they see no response and fail
        logger.warning("TV connection lost: %s", reason)
        self._fire(self.on_disconnect)

    # ---------- requests and subscriptions ----------
    def _send(self, msg):
        ws = self._ws
        if ws is None:
            raise TVError(self.last_error or 'Not connected to the TV')
        try:
            with self._send_lock:
                ws.send(json.dumps(msg))
        except (websocket.WebSocketException, OSError) as e:
            logger.warning("Send to TV failed: %s", e)
            self._drop(ws, friendly_error(e))
            raise TVError(friendly_error(e)) from e

    def request(self, uri, payload=None, timeout=None):
        """Send an ssap:// request and return the response payload. Raises TVError."""
        for attempt in range(2):
            if not self.connected and not self.connect():
                raise TVError(self.last_error or 'Not connected to the TV')
            mid = f'req_{next(self._ids)}'
            slot = [threading.Event(), None]
            self._pending[mid] = slot
            msg = {'id': mid, 'type': 'request', 'uri': f'ssap://{uri}'}
            if payload is not None:
                msg['payload'] = payload
            try:
                try:
                    self._send(msg)
                except TVError:
                    if attempt:
                        raise
                    continue  # the socket was dead: reconnect once and retry
                if not slot[0].wait(timeout or self.REQUEST_TIMEOUT):
                    raise TVTimeout(f"The TV didn't respond to {uri}")
            finally:
                self._pending.pop(mid, None)

            resp = slot[1]
            if resp is None:
                raise TVError(self.last_error or 'Connection to the TV was lost')
            if resp.get('type') == 'error':
                raise TVError(resp.get('error') or 'TV returned an error')
            body = resp.get('payload') or {}
            if body.get('returnValue') is False:
                raise TVError(body.get('errorText') or 'TV returned an error')
            return body

    def subscribe(self, uri, callback, payload=None):
        """Call callback(payload) now and every time the value changes. Survives reconnects."""
        sid = f'sub_{next(self._ids)}'
        self._subs[sid] = (uri, payload, callback)
        if self.connected:
            self._send_subscribe(sid, uri, payload)
        return sid

    def _send_subscribe(self, sid, uri, payload):
        msg = {'id': sid, 'type': 'subscribe', 'uri': f'ssap://{uri}'}
        if payload is not None:
            msg['payload'] = payload
        try:
            self._send(msg)
        except TVError as e:
            logger.warning("Could not subscribe to %s: %s", uri, e)

    # ---------- helpers ----------
    def _fire(self, callbacks):
        for cb in callbacks:
            self._events.submit(self._safe_call, cb)

    @staticmethod
    def _safe_call(fn, *args):
        try:
            fn(*args)
        except Exception:
            logger.exception("TV callback failed")
