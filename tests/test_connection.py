"""SSAPConnection request routing, tested against a fake socket (no TV needed)."""

import json
import queue
import threading
import unittest

import websocket

from backend.tv.connection import SSAPConnection
from backend.tv.errors import TVError, TVTimeout


class FakeSocket:
    """Stands in for the TV's websocket. `replies` maps a uri to the payload the TV answers with;
    uris not in it are never answered (like channel calls on a TV without channels)."""

    def __init__(self, replies):
        self.replies = replies
        self.inbox = queue.Queue()
        self.sent = []

    def send(self, text):
        msg = json.loads(text)
        self.sent.append(msg)
        uri = msg.get('uri', '').removeprefix('ssap://')
        if uri in self.replies:
            reply_type = 'response'
            self.inbox.put(json.dumps({'id': msg['id'], 'type': reply_type, 'payload': self.replies[uri]}))

    def push(self, msg):
        self.inbox.put(json.dumps(msg))

    def recv_data(self, control_frame=False):
        try:
            return websocket.ABNF.OPCODE_TEXT, self.inbox.get(timeout=0.2).encode()
        except queue.Empty:
            raise websocket.WebSocketTimeoutException() from None

    def ping(self):
        pass

    def abort(self):
        self.inbox.put(None)


def connected(replies):
    conn = SSAPConnection('tv', 3001, '/nonexistent/key.json')
    conn.REQUEST_TIMEOUT = 0.3
    ws = FakeSocket(replies)
    conn._ws = ws
    conn.connected = True
    threading.Thread(target=conn._read_loop, args=(ws,), daemon=True).start()
    return conn, ws


class ConnectionTest(unittest.TestCase):
    def test_request_returns_payload(self):
        conn, _ = connected({'audio/getVolume': {'returnValue': True, 'volume': 12}})
        self.assertEqual(conn.request('audio/getVolume')['volume'], 12)

    def test_unanswered_request_times_out_but_keeps_connection(self):
        conn, _ = connected({'audio/getVolume': {'returnValue': True, 'volume': 7}})
        with self.assertRaises(TVTimeout):
            conn.request('tv/getCurrentChannel')
        self.assertTrue(conn.connected)
        self.assertEqual(conn.request('audio/getVolume')['volume'], 7)

    def test_tv_error_is_raised(self):
        conn, _ = connected({'tv/switchInput': {'returnValue': False, 'errorText': 'no such input'}})
        with self.assertRaisesRegex(TVError, 'no such input'):
            conn.request('tv/switchInput', {'inputId': 'HDMI_9'})

    def test_subscription_receives_pushes(self):
        conn, ws = connected({})
        got = queue.Queue()
        sid = conn.subscribe('audio/getVolume', got.put)
        ws.push({'id': sid, 'type': 'response', 'payload': {'volume': 30}})
        ws.push({'id': sid, 'type': 'response', 'payload': {'volume': 31}})
        self.assertEqual(got.get(timeout=1)['volume'], 30)
        self.assertEqual(got.get(timeout=1)['volume'], 31)
        self.assertEqual(ws.sent[0]['type'], 'subscribe')


if __name__ == '__main__':
    unittest.main()
