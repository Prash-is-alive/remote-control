"""Remote buttons, keyboard and pointer (HTTP fallbacks; the page normally uses /api/tv/ws)."""

import logging

from flask import Blueprint
from werkzeug.exceptions import BadRequest

from ..extensions import tv
from .responses import body, clamp, ok, require

bp = Blueprint('remote', __name__, url_prefix='/api/tv')
logger = logging.getLogger(__name__)

ALLOWED_BUTTONS = frozenset({
    'UP', 'DOWN', 'LEFT', 'RIGHT', 'ENTER', 'BACK', 'HOME', 'MENU', 'EXIT', 'INFO',
    'MUTE', 'VOLUMEUP', 'VOLUMEDOWN', 'CHANNELUP', 'CHANNELDOWN',
    'PLAY', 'PAUSE', 'STOP', 'REWIND', 'FASTFORWARD',
    'RED', 'GREEN', 'YELLOW', 'BLUE', 'ASTERISK', 'CC', 'DASH', 'GUIDE', 'LIST',
    '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
})


def check_button(name):
    """The button name in upper case; 400 Bad Request if it isn't an allowed remote button."""
    name = str(name or '').upper()
    if name not in ALLOWED_BUTTONS:
        raise BadRequest(f'Unknown button: {name}')
    return name


@bp.post('/button')
def button():
    """{"name": "MUTE"}"""
    name = check_button(body().get('name'))
    logger.info("remote: button %s (http)", name)
    tv.button(name)
    return ok(name=name)


@bp.post('/volume')
def volume():
    """{"volume": 25}: set an exact volume (0-100)."""
    level = clamp(require(body(), 'volume', int), 0, 100)
    tv.set_volume(level)
    return ok(volume=level)


@bp.post('/text')
def text():
    """Type text into the TV's focused text field: {"text": "...", "enter": true}"""
    data = body()
    tv.type_text(require(data, 'text'), enter=data.get('enter', True))
    return ok()


@bp.post('/keyboard')
def keyboard():
    """Live-typing edit: {"delete": 2, "insert": "ab", "enter": false} (applied in that order)."""
    data = body()
    if data.get('delete'):
        tv.delete_chars(clamp(data['delete'], 0, 500))
    if data.get('insert'):
        tv.insert_text(str(data['insert']))
    if data.get('enter'):
        tv.send_enter()
    return ok()


@bp.post('/pointer/move')
def pointer_move():
    data = body()
    tv.pointer_move(clamp(data.get('dx', 0), -500, 500), clamp(data.get('dy', 0), -500, 500))
    return ok()


@bp.post('/pointer/click')
def pointer_click():
    tv.pointer_click()
    return ok()


@bp.post('/pointer/scroll')
def pointer_scroll():
    data = body()
    tv.pointer_scroll(clamp(data.get('dx', 0), -200, 200), clamp(data.get('dy', 0), -200, 200))
    return ok()
