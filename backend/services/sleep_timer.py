"""Turns the TV off after a delay. Runs in the backend, so it works even with the phone locked."""

import logging
import threading
import time

logger = logging.getLogger(__name__)


class SleepTimer:
    def __init__(self, action, on_change=None):
        self._action = action          # called when the timer fires
        self._on_change = on_change    # called whenever the timer is set, cancelled or fires
        self._timer = None
        self._ends_at = None
        self._lock = threading.Lock()

    def start(self, seconds):
        with self._lock:
            self._cancel_locked()
            self._ends_at = time.monotonic() + seconds
            self._timer = threading.Timer(seconds, self._fire)
            self._timer.daemon = True
            self._timer.start()
        logger.info("Sleep timer set for %d min", round(seconds / 60))
        self._changed()

    def cancel(self):
        with self._lock:
            was_running = self._timer is not None
            self._cancel_locked()
        if was_running:
            logger.info("Sleep timer cancelled")
            self._changed()

    def remaining(self):
        """Seconds left, or None when no timer is set."""
        ends_at = self._ends_at
        return None if ends_at is None else max(0, round(ends_at - time.monotonic()))

    def _cancel_locked(self):
        if self._timer:
            self._timer.cancel()
        self._timer = None
        self._ends_at = None

    def _fire(self):
        with self._lock:
            self._timer = None
            self._ends_at = None
        logger.info("Sleep timer finished, turning the TV off")
        try:
            self._action()
        except Exception as e:
            logger.error("Sleep timer could not turn the TV off: %s", e)
        self._changed()

    def _changed(self):
        if self._on_change:
            try:
                self._on_change()
            except Exception:
                logger.exception("Sleep timer change callback failed")
