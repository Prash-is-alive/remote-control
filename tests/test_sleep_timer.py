import threading
import time
import unittest

from backend.services.sleep_timer import SleepTimer


class SleepTimerTest(unittest.TestCase):
    def test_fires_action_and_clears(self):
        fired = threading.Event()
        changes = []
        timer = SleepTimer(action=fired.set, on_change=lambda: changes.append(timer.remaining()))
        timer.start(0.05)
        self.assertIsNotNone(timer.remaining())
        self.assertTrue(fired.wait(1))
        time.sleep(0.02)
        self.assertIsNone(timer.remaining())
        self.assertEqual(len(changes), 2)  # set, then fired

    def test_cancel(self):
        fired = threading.Event()
        timer = SleepTimer(action=fired.set)
        timer.start(0.1)
        timer.cancel()
        self.assertIsNone(timer.remaining())
        self.assertFalse(fired.wait(0.2))

    def test_restart_replaces_previous(self):
        calls = []
        timer = SleepTimer(action=lambda: calls.append(1))
        timer.start(0.05)
        timer.start(10)
        time.sleep(0.15)
        self.assertEqual(calls, [])
        self.assertGreater(timer.remaining(), 5)
        timer.cancel()

    def test_failing_action_still_clears(self):
        def boom():
            raise RuntimeError('TV unreachable')
        done = threading.Event()
        timer = SleepTimer(action=boom, on_change=lambda: timer.remaining() is None and done.set())
        timer.start(0.05)
        self.assertTrue(done.wait(1))


if __name__ == '__main__':
    unittest.main()
