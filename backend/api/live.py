"""/api/tv/ws: one persistent socket per open remote.

Browser -> server (compact text, sent at up to 60 per second):
    m dx dy     move pointer          s dx dy   scroll
    c           click                 b NAME    press a remote button
    v N         set volume to N (0-100), sent while dragging the VOL control
    t <text>    insert text           d N       delete N characters
    k           press Enter in the TV's text field
    p           ping

Server -> browser (JSON):
    {"type": "status", ...}   live TV status, sent on connect and on every change
    {"type": "error", "message": "..."}
    {"type": "pong"}
"""

import json
import logging

from werkzeug.exceptions import BadRequest

from ..extensions import sock, status_hub, tv
from .remote import check_button
from .responses import clamp

logger = logging.getLogger(__name__)


def handle(msg):
    """Run one client message. Returns a reply dict or None."""
    if msg.startswith('t '):  # text keeps its spaces, so handle it before splitting
        tv.insert_text(msg[2:])
        return None
    parts = msg.split()
    kind = parts[0]
    if kind == 'm':
        tv.pointer_move(clamp(parts[1], -500, 500), clamp(parts[2], -500, 500))
    elif kind == 's':
        tv.pointer_scroll(clamp(parts[1], -200, 200), clamp(parts[2], -200, 200))
    elif kind == 'c':
        logger.info("remote: click")
        tv.pointer_click()
    elif kind == 'b':
        try:
            name = check_button(parts[1] if len(parts) > 1 else '')
        except BadRequest as e:
            return {'type': 'error', 'message': e.description}
        logger.info("remote: button %s", name)  # logged so unexpected presses can be traced
        tv.button(name)
    elif kind == 'v':
        tv.set_volume(clamp(parts[1], 0, 100))
    elif kind == 'd':
        tv.delete_chars(clamp(parts[1], 0, 500))
    elif kind == 'k':
        tv.send_enter()
    elif kind == 'p':
        return {'type': 'pong'}
    return None


@sock.route('/api/tv/ws')
def live(ws):
    client = status_hub.add_client(ws)
    try:
        while True:
            msg = ws.receive()
            if msg is None:
                break
            if not msg.strip():
                continue
            try:
                reply = handle(msg)
            except Exception as e:
                reply = {'type': 'error', 'message': str(e) or e.__class__.__name__}
            if reply:
                client.send(json.dumps(reply))
    finally:
        status_hub.remove_client(ws)
