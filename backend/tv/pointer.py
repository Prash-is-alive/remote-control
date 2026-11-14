"""The TV's "pointer input" socket: remote buttons, pointer movement, clicks and scrolling."""

import logging
import threading

import websocket

from .connection import friendly_error, open_socket
from .errors import TVError

logger = logging.getLogger(__name__)


class PointerInput:
    """Second websocket whose address the TV hands out on request. Opened lazily, reopened on failure.

    Has its own lock so pointer moves never wait behind a slow request on the main socket.

    The TV pings this socket about every 45 s. If nobody answers, it silently stops acting on
    anything sent here while keeping the connection open, so sends still "succeed". A reader
    thread therefore keeps draining the socket: websocket-client answers pings while reading,
    and the reader also notices when the TV closes the socket.
    """

    READ_TIMEOUT = 30

    def __init__(self, conn):
        self.conn = conn
        self._ws = None
        self._lock = threading.Lock()

    def _open(self):
        path = self.conn.request('com.webos.service.networkinput/getPointerInputSocket')['socketPath']
        ws = open_socket(path)
        ws.settimeout(self.READ_TIMEOUT)
        threading.Thread(target=self._drain, args=(ws,), daemon=True, name='tv-pointer-reader').start()
        return ws

    def _drain(self, ws):
        """Read (and discard) everything the TV sends, answering its pings, until the socket dies."""
        reason = 'closed by TV'
        try:
            while True:
                try:
                    opcode, _ = ws.recv_data(control_frame=True)  # replies to pings automatically
                except websocket.WebSocketTimeoutException:
                    continue
                if opcode == websocket.ABNF.OPCODE_CLOSE:
                    break
        except Exception as e:
            reason = str(e) or e.__class__.__name__
        with self._lock:
            if self._ws is ws:
                logger.info("Pointer socket closed (%s); it will reopen on next use", reason)
                self._close_locked()

    def _send(self, message):
        with self._lock:
            for attempt in range(2):
                try:
                    if self._ws is None:
                        self._ws = self._open()
                    self._ws.send(message)
                    return
                except (websocket.WebSocketException, OSError) as e:
                    logger.warning("Pointer socket error (%s), reopening", e)
                    self._close_locked()
                    if attempt:
                        raise TVError(friendly_error(e))

    def _close_locked(self):
        if self._ws is not None:
            try:
                self._ws.abort()
            except Exception:
                pass
        self._ws = None

    def close(self):
        with self._lock:
            self._close_locked()

    def button(self, name):
        self._send(f'type:button\nname:{name}\n\n')

    def move(self, dx, dy):
        self._send(f'type:move\ndx:{int(dx)}\ndy:{int(dy)}\ndown:0\n\n')

    def click(self):
        self._send('type:click\n\n')

    def scroll(self, dx, dy):
        self._send(f'type:scroll\ndx:{int(dx)}\ndy:{int(dy)}\n\n')
