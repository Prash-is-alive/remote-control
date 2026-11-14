"""Shared, process-wide objects: the TV client, live status hub, sleep timer and websocket extension."""

from flask_sock import Sock

from . import config
from .services.sleep_timer import SleepTimer
from .services.status import StatusHub
from .tv import LGWebOSTV

sock = Sock()

tv = LGWebOSTV(config.TV_IP, config.TV_PORT, config.TV_MAC, config.TV_KEY_FILE)

# The timer's countdown is part of the live status every open remote sees.
sleep_timer = SleepTimer(action=tv.power_off, on_change=lambda: status_hub.broadcast())
status_hub = StatusHub(tv, sleep_timer_remaining=sleep_timer.remaining)
