"""Which app is "in front" when webOS draws Home over a running app (captured from the real TV)."""

import unittest

from backend.tv.client import LGWebOSTV

BROWSER = {'windowId': '', 'appId': 'com.webos.app.browser', 'windowType': '_WEBOS_WINDOW_TYPE_CARD',
           'params': {}, 'processId': '4877', 'windowGroup': False}
HOME = {'windowId': '', 'appId': 'com.webos.app.fullhome', 'windowType': '_WEBOS_WINDOW_TYPE_HOME',
        'params': {}, 'processId': '3852', 'windowGroup': False}


class ForegroundTest(unittest.TestCase):
    def test_home_over_an_app_is_home(self):
        payload = {'foregroundAppInfo': [BROWSER, HOME], 'returnValue': True}
        self.assertEqual(LGWebOSTV.foreground_from(payload), 'com.webos.app.fullhome')

    def test_app_alone_is_the_app(self):
        payload = {'foregroundAppInfo': [BROWSER], 'returnValue': True}
        self.assertEqual(LGWebOSTV.foreground_from(payload), 'com.webos.app.browser')

    def test_plain_payload_still_works(self):
        payload = {'appId': 'netflix', 'windowId': '', 'processId': ''}
        self.assertEqual(LGWebOSTV.foreground_from(payload), 'netflix')

    def test_nothing_in_front(self):
        self.assertIsNone(LGWebOSTV.foreground_from({'foregroundAppInfo': []}))
        self.assertIsNone(LGWebOSTV.foreground_from({'appId': ''}))

    def test_home_has_a_friendly_name(self):
        tv = LGWebOSTV('192.168.1.106', key_file='/nonexistent/key.json')
        self.assertEqual(tv.app_name('com.webos.app.fullhome'), 'Home screen')


if __name__ == '__main__':
    unittest.main()
