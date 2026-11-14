"""Everything the TV will say about itself, gathered from several APIs into labelled sections.

There is no single "about" endpoint. Sources (all available with the normal pairing):
  com.webos.service.update/getCurrentSWInformation   firmware, OTA id, country, language
  system/getSystemInfo                                model, receiver type
  config/getConfigs  tv.nyx.* and tv.model.*          platform and bootloader versions, ~100 hardware keys
  com.webos.service.connectionmanager/getinfo         wired and Wi-Fi MAC addresses
  settings/getSystemSettings                          name on the network, picture backlight
  com.webos.service.eim/getAllInputStatus             which inputs have something plugged in
  audio, power state and foreground app               live state

Each source is optional: if one fails the others still show, and the failure is listed. The result is
generic ({title, items: [[label, value]]}) so the page simply renders it.
"""

from ..tv import TVError

SOUND_OUTPUTS = {
    'tv_speaker': 'TV speakers',
    'external_arc': 'HDMI ARC',
    'external_optical': 'Optical',
    'bt_soundbar': 'Bluetooth soundbar',
    'headphone': 'Headphones',
    'lineout': 'Line out',
    'tv_external_speaker': 'TV speakers + external',
}
PANEL_MAKERS = {
    'LGD': 'LG Display', 'SDC': 'Samsung Display', 'BOE': 'BOE',
    'AUO': 'AU Optronics', 'CSOT': 'CSOT', 'INX': 'Innolux',
}
DISPLAY_TYPES = {'LCD DISPLAY': 'LCD', 'OLED DISPLAY': 'OLED'}
POWER_LABELS = {
    'Active': 'On', 'Screen Off': 'Screen off (sound on)', 'Screen Saver': 'Screen saver',
    'Active Standby': 'Standby', 'Suspend': 'Standby',
}
FALSY_FLAGS = {'', 'off', 'false', 'none', 'not support', 'vrr_off'}


def _yes_no(value):
    """'Yes'/'No' for a capability flag, or None when the TV doesn't report it."""
    if value is None:
        return None
    if isinstance(value, str):
        return 'No' if value.lower() in FALSY_FLAGS else 'Yes'
    return 'Yes' if value else 'No'


def _joined(*parts):
    return ' · '.join(p for p in parts if p) or None


def _section(title, items):
    """Drop rows whose value is unknown, and the whole section if nothing is left."""
    rows = [[label, str(value)] for label, value in items if value not in (None, '', [])]
    return {'title': title, 'items': rows} if rows else None


def gather(tv):
    errors = []

    def fetch(label, uri, payload=None):
        try:
            return tv.request(uri, payload, timeout=5)
        except TVError as e:
            errors.append(f'{label}: {e}')
            return {}

    def setting(category, key):
        return fetch(key, 'settings/getSystemSettings', {'category': category, 'keys': [key]}) \
            .get('settings', {}).get(key)

    # First call without the safety net: if the TV is off, say so once instead of listing every failure.
    sw = tv.request('com.webos.service.update/getCurrentSWInformation', timeout=5)
    system = fetch('system info', 'system/getSystemInfo')
    cfg = fetch('hardware config', 'config/getConfigs', {'configNames': ['tv.nyx.*', 'tv.model.*']}).get('configs', {})
    net = fetch('network', 'com.webos.service.connectionmanager/getinfo')
    inputs = fetch('inputs', 'com.webos.service.eim/getAllInputStatus').get('devices', [])
    volume = fetch('volume', 'audio/getVolume')
    volume = volume.get('volumeStatus', volume)
    sound = fetch('sound output', 'audio/getSoundOutput').get('soundOutput')
    power = fetch('power', 'com.webos.service.tvpower/power/getPowerState').get('state')
    app_id = tv.foreground_from(fetch('current app', tv.FOREGROUND_URI, dict(tv.FOREGROUND_PAYLOAD)))

    def model(key):
        return cfg.get(f'tv.model.{key}')

    def nyx(key):
        return cfg.get(f'tv.nyx.{key}')

    wired = (net.get('wiredInfo') or {}).get('macAddress')
    wifi = (net.get('wifiInfo') or {}).get('macAddress')
    mac = (tv.mac or '').lower()
    connection = 'Ethernet (wired)' if mac and mac == (wired or '').lower() else \
        'Wi-Fi' if mac and mac == (wifi or '').lower() else None

    inches = model('moduleInchType')
    display = DISPLAY_TYPES.get(model('displayType'), model('displayType'))
    backlight_type = model('moduleBackLightType')
    firmware = nyx('firmwareVersion') or (f"{sw['major_ver']}.{sw.get('minor_ver')}" if sw.get('major_ver') else None)
    level = volume.get('volume')

    sections = [
        _section('Device', [
            ('Brand', model('TVBrandName')),
            ('Manufacturer', model('TVManufacturer')),
            ('Model', system.get('modelName') or model('modelname')),
            ('Screen', f'{inches}" {display or ""}'.strip() if inches else display),
            ('Panel', _joined(PANEL_MAKERS.get(model('moduleMakerType'), model('moduleMakerType')),
                              backlight_type and f'{backlight_type}-lit backlight')),
            ('Serial number', model('serialnumber')),
            ('Name on the network', setting('network', 'deviceName')),
        ]),
        _section('Software', [
            ('webOS', sw.get('product_name')),
            ('Firmware', firmware),
            ('Platform version', nyx('platformVersion')),
            ('Bootloader', (nyx('bootloaderVersion') or '').split('/')[0] or None),
            ('OTA ID', nyx('otaId') or sw.get('model_name')),
            ('Region', _joined(sw.get('country'), sw.get('language_code'))),
            ('Broadcast system', nyx('tvBroadcastSystem') or system.get('receiverType')),
        ]),
        _section('Picture & sound', [
            ('HDR', _yes_no(model('supportHDR'))),
            ('Dolby Vision', _yes_no(model('supportDolbyVisionHDR'))),
            ('Variable refresh rate', _yes_no(model('supportVRR'))),
            ('Local dimming', _yes_no(model('supportLocalDimming'))),
            ('Speakers', _joined(model('audioSpkWatt'), model('soundModeType')) if model('audioSpkWatt') else None),
            ('Headphone output', _yes_no(model('supportHeadPhone'))),
        ]),
        _section('Network', [
            ('IP address', tv.ip),
            ('Connected by', connection),
            ('Wired MAC', wired),
            ('Wi-Fi MAC', wifi),
            ('Wireless', (model('wifiType') or '').replace('WiFi_BT', 'Wi-Fi + Bluetooth') or None),
            ('Wake-on-LAN', _yes_no(model('supportWol'))),
            ('Quick Start+', 'Supported' if model('instantBoot') == 'quickStartPlus' else None),
            ('USB ports', model('maxInputNumberUsb')),
        ]),
        _section('Inputs', [
            (d.get('label') or d.get('id'), 'Something connected' if d.get('connected') else 'Nothing connected')
            for d in inputs
        ]),
        _section('Right now', [
            ('Power', POWER_LABELS.get(power, power)),
            ('On screen', tv.app_name(app_id) if app_id else None),
            ('Volume', None if level is None else f"{level}{' (muted)' if volume.get('muteStatus') else ''}"),
            ('Sound output', SOUND_OUTPUTS.get(sound, sound)),
            ('Backlight', setting('picture', 'backlight')),
        ]),
    ]
    return {'sections': [s for s in sections if s], 'errors': errors}
