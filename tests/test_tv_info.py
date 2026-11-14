"""TV info gathering against a stubbed TV (no TV needed)."""

import unittest

from backend.services.tv_info import gather
from backend.tv.client import LGWebOSTV
from backend.tv.errors import TVError

SETTINGS = {'deviceName': 'webOS TV VS43UWA2A', 'backlight': 85}
RESPONSES = {
    'com.webos.service.update/getCurrentSWInformation': {
        'product_name': 'webOSTV 5.0', 'major_ver': '04', 'minor_ver': '60.95',
        'country': 'IN', 'language_code': 'en-IN'},
    'system/getSystemInfo': {'modelName': 'VS43UWA2A', 'receiverType': 'DVB'},
    'config/getConfigs': {'configs': {
        'tv.nyx.firmwareVersion': '04.60.95', 'tv.nyx.platformVersion': '5.6.0',
        'tv.nyx.bootloaderVersion': '6.00.140/6.00.140',
        'tv.model.TVBrandName': 'VISE', 'tv.model.moduleInchType': '43', 'tv.model.displayType': 'LCD DISPLAY',
        'tv.model.moduleMakerType': 'LGD', 'tv.model.supportHDR': True, 'tv.model.supportVRR': 'vrr_off',
        'tv.model.audioSpkWatt': '10W', 'tv.model.serialnumber': 'ABC123'}},
    'com.webos.service.connectionmanager/getinfo': {
        'wiredInfo': {'macAddress': 'AC:5A:F0:44:40:48'}, 'wifiInfo': {'macAddress': '54:77:87:B0:A0:4E'}},
    'com.webos.service.eim/getAllInputStatus': {'devices': [
        {'id': 'AV_1', 'label': 'AV', 'connected': True}, {'id': 'HDMI_1', 'label': 'HDMI 1', 'connected': False}]},
    'audio/getVolume': {'volumeStatus': {'volume': 11, 'muteStatus': True}},
    'audio/getSoundOutput': {'soundOutput': 'tv_speaker'},
    'com.webos.service.tvpower/power/getPowerState': {'state': 'Active'},
    'com.webos.applicationManager/getForegroundAppInfo': {'foregroundAppInfo': [
        {'appId': 'netflix', 'windowType': '_WEBOS_WINDOW_TYPE_CARD'}]},
}


class FakeTV:
    ip = '192.168.1.106'
    mac = 'ac:5a:f0:44:40:48'
    FOREGROUND_URI = LGWebOSTV.FOREGROUND_URI
    FOREGROUND_PAYLOAD = LGWebOSTV.FOREGROUND_PAYLOAD
    foreground_from = LGWebOSTV.foreground_from

    def __init__(self, failing=()):
        self.failing = set(failing)

    def request(self, uri, payload=None, timeout=None):
        if uri in self.failing:
            raise TVError('404 no such service or method')
        if uri == 'settings/getSystemSettings':
            key = payload['keys'][0]
            return {'settings': {key: SETTINGS[key]}}
        return RESPONSES.get(uri, {})

    def app_name(self, app_id):
        return {'netflix': 'Netflix'}.get(app_id)


def as_dict(result):
    return {s['title']: dict(s['items']) for s in result['sections']}


class GatherTest(unittest.TestCase):
    def test_sections_and_formatting(self):
        info = as_dict(gather(FakeTV()))
        self.assertEqual(info['Device']['Brand'], 'VISE')
        self.assertEqual(info['Device']['Screen'], '43" LCD')
        self.assertTrue(info['Device']['Panel'].startswith('LG Display'))
        self.assertEqual(info['Software']['Firmware'], '04.60.95')
        self.assertEqual(info['Software']['Bootloader'], '6.00.140')
        self.assertEqual(info['Picture & sound']['HDR'], 'Yes')
        self.assertEqual(info['Picture & sound']['Variable refresh rate'], 'No')
        self.assertEqual(info['Network']['Connected by'], 'Ethernet (wired)')
        self.assertEqual(info['Inputs'], {'AV': 'Something connected', 'HDMI 1': 'Nothing connected'})
        self.assertEqual(info['Right now']['Volume'], '11 (muted)')
        self.assertEqual(info['Right now']['On screen'], 'Netflix')
        self.assertEqual(info['Right now']['Sound output'], 'TV speakers')
        self.assertEqual(info['Right now']['Backlight'], '85')
        self.assertEqual(info['Device']['Name on the network'], 'webOS TV VS43UWA2A')

    def test_home_screen_over_an_app(self):
        tv = FakeTV()
        tv.app_name = lambda app_id: {'com.webos.app.fullhome': 'Home screen'}.get(app_id)
        original = RESPONSES['com.webos.applicationManager/getForegroundAppInfo']
        RESPONSES['com.webos.applicationManager/getForegroundAppInfo'] = {'foregroundAppInfo': [
            {'appId': 'com.webos.app.browser', 'windowType': '_WEBOS_WINDOW_TYPE_CARD'},
            {'appId': 'com.webos.app.fullhome', 'windowType': '_WEBOS_WINDOW_TYPE_HOME'}]}
        try:
            self.assertEqual(as_dict(gather(tv))['Right now']['On screen'], 'Home screen')
        finally:
            RESPONSES['com.webos.applicationManager/getForegroundAppInfo'] = original

    def test_one_failing_source_keeps_the_rest(self):
        result = gather(FakeTV(failing={'com.webos.service.eim/getAllInputStatus'}))
        info = as_dict(result)
        self.assertNotIn('Inputs', info)
        self.assertIn('Device', info)
        self.assertEqual(len(result['errors']), 1)
        self.assertIn('inputs', result['errors'][0])

    def test_tv_off_raises_once(self):
        with self.assertRaises(TVError):
            gather(FakeTV(failing={'com.webos.service.update/getCurrentSWInformation'}))


if __name__ == '__main__':
    unittest.main()
