"""Power toggle decisions (no TV needed: the connection is stubbed)."""

import unittest
from unittest import mock

from backend.tv.client import LGWebOSTV
from backend.tv.errors import TVTimeout


def make_tv(connected=True, state='Active', state_error=None):
    tv = LGWebOSTV('192.168.1.106', mac='aa:bb:cc:dd:ee:ff', key_file='/nonexistent/key.json')
    tv.conn.connected = connected
    tv.conn.connect = mock.Mock(return_value=connected)
    tv.conn.close = mock.Mock(side_effect=lambda *a: setattr(tv.conn, 'connected', False))

    def request(uri, payload=None, timeout=None):
        if uri.endswith('getPowerState'):
            if state_error:
                raise state_error
            return {'state': state}
        return {}

    tv.conn.request = mock.Mock(side_effect=request)
    tv.wake_on_lan = mock.Mock()
    return tv


def sent(tv, uri):
    return any(call.args[0] == uri for call in tv.conn.request.call_args_list)


class TogglePowerTest(unittest.TestCase):
    def test_on_turns_off_and_holds_reconnects(self):
        tv = make_tv(state='Active')
        self.assertFalse(tv.toggle_power())
        self.assertTrue(sent(tv, 'system/turnOff'))
        tv.wake_on_lan.assert_not_called()
        self.assertTrue(tv.turning_off)
        self.assertFalse(tv.conn.connected)  # dropped right away, not left to go stale

    def test_screen_off_still_counts_as_on(self):
        tv = make_tv(state='Screen Off')
        self.assertFalse(tv.toggle_power())
        self.assertTrue(sent(tv, 'system/turnOff'))

    def test_unreachable_wakes(self):
        tv = make_tv(connected=False)
        self.assertTrue(tv.toggle_power())
        tv.wake_on_lan.assert_called_once()

    def test_stale_connection_not_answering_wakes_instead_of_turning_off(self):
        # The bug: the TV was off, the socket looked connected, the state request timed out
        # and the old code assumed "on" and sent turnOff instead of Wake-on-LAN.
        tv = make_tv(connected=True, state_error=TVTimeout('no answer'))
        self.assertTrue(tv.toggle_power())
        tv.wake_on_lan.assert_called_once()
        self.assertFalse(sent(tv, 'system/turnOff'))
        probe = next(c for c in tv.conn.request.call_args_list if c.args[0].endswith('getPowerState'))
        timeout = probe.kwargs.get('timeout', probe.args[2] if len(probe.args) > 2 else None)
        self.assertEqual(timeout, LGWebOSTV.POWER_PROBE_TIMEOUT)  # short probe, not the 6 s default

    def test_standby_wakes(self):
        tv = make_tv(state='Active Standby')
        self.assertTrue(tv.toggle_power())
        tv.wake_on_lan.assert_called_once()

    def test_power_pressed_again_while_turning_off_wakes(self):
        tv = make_tv(state='Active')
        tv.toggle_power()                      # off
        tv.conn.request.reset_mock()
        self.assertTrue(tv.toggle_power())     # pressed again a moment later
        tv.wake_on_lan.assert_called_once()
        self.assertFalse(tv.conn.request.called)
        self.assertFalse(tv.turning_off)

    def test_no_reconnect_while_turning_off(self):
        tv = LGWebOSTV('192.168.1.106', key_file='/nonexistent/key.json')
        tv.conn.hold_off(20)
        with mock.patch('backend.tv.connection.open_socket') as open_socket:
            self.assertFalse(tv.conn.connect())
            open_socket.assert_not_called()
        self.assertEqual(tv.last_error, 'The TV is turning off')


if __name__ == '__main__':
    unittest.main()
