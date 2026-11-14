"""Connection, live status, power, screen and sleep timer."""

from datetime import datetime

from flask import Blueprint

from ..extensions import sleep_timer, status_hub, tv
from ..tv import TVError
from .responses import body, ok, require

bp = Blueprint('system', __name__, url_prefix='/api')

SLEEP_MAX_MINUTES = 12 * 60


@bp.get('/health')
def health():
    return ok(timestamp=datetime.now().isoformat(), tv={'connected': tv.connected, 'paired': tv.paired})


@bp.get('/tv/connect')
def connect():
    """Connect to the TV. The first time, the TV shows an "Allow" prompt (up to 60 s)."""
    if not tv.connect():
        raise TVError(tv.last_error or 'Could not connect to the TV')
    return ok(connected=True)


@bp.get('/tv/status')
def status():
    """Same data the /api/tv/ws socket pushes live."""
    return ok(**status_hub.snapshot())


@bp.post('/tv/power')
def power():
    """Toggle power: off over the network, on via Wake-on-LAN."""
    return ok(power=tv.toggle_power())


@bp.post('/tv/screen')
def screen():
    """{"on": false} turns the picture off (sound keeps playing); {"on": true} turns it back on."""
    on = bool(body().get('on'))
    tv.screen_on() if on else tv.screen_off()
    return ok(on=on)


@bp.get('/tv/sleep')
def sleep_status():
    return ok(remaining=sleep_timer.remaining())


@bp.post('/tv/sleep')
def sleep_set():
    """{"minutes": 30} turns the TV off in 30 minutes; {"minutes": 0} cancels."""
    minutes = require(body(), 'minutes', float)
    if minutes <= 0:
        sleep_timer.cancel()
    else:
        sleep_timer.start(min(minutes, SLEEP_MAX_MINUTES) * 60)
    return ok(remaining=sleep_timer.remaining())


@bp.delete('/tv/sleep')
def sleep_cancel():
    sleep_timer.cancel()
    return ok(remaining=None)
