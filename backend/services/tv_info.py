"""Everything the TV will say about itself, gathered from several APIs into labelled sections.

There's no single "about" endpoint. Sources (all reachable with the normal pairing):
  com.webos.service.update/getCurrentSWInformation   firmware, OTA id, country, language
  system/getSystemInfo                                model, receiver type
  config/getConfigs  tv.nyx.* + tv.model.*            platform/bootloader versions, ~100 hardware keys
  com.webos.service.connectionmanager/getinfo         wired / Wi-Fi MAC addresses
  settings/getSystemSettings (network.deviceName)     name shown to phones
  com.webos.service.eim/getAllInputStatus             which inputs have something plugged in
  audio/getVolume, audio/getSoundOutput, power state, foreground app, picture backlight

Each source is optional: if one fails, the others still show and the failure is listed.
The response is generic ({title, items: [[label, value]]}) so the page just renders it.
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
PANEL_MAKERS = {'LGD': 'LG Display', 'SDC': 'Samsung Display', 'BOE': 'BOE', 'AUO': 'AU Optronics', 'CSOT': 'CSOT', 'INX': 'Innolux'}
DISPLAY_TYPES = {'LCD DISPLAY': 'LCD', 'OLED DISPLAY': 'OLED'}
POWER = {'Active': 'On', 'Screen Off': 'Screen off (sound on)', 'Screen Saver': 'Screen saver',
         'Active Standby': 'Standby', 'Suspend': 'Standby'}


def _yes_no(value):
    if isinstance(value, str):
        return 'No' if value.lower() in ('', 'off', 'false', 'none', 'not support', 'vrr_off') else 'Yes'
    return 'Yes' if value else 'No'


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

    # First call without the safety net: if the TV is off, say so instead of six partial failures.
    sw = tv.request('com.webos.service.update/getCurrentSWInformation', timeout=5)
    system = fetch('system info', 'system/getSystemInfo')
    cfg = fetch('hardware config', 'config/getConfigs', {'configNames': ['tv.nyx.*', 'tv.model.*']}).get('configs', {})
    model = lambda key: cfg.get(f'tv.model.{key}')
    nyx = lambda key: cfg.get(f'tv.nyx.{key}')
    net = fetch('network', 'com.webos.service.connectionmanager/getinfo')
    name = fetch('device name', 'settings/getSystemSettings',
                 {'category': 'network', 'keys': ['deviceName']}).get('settings', {}).get('deviceName')
    picture = fetch('picture', 'settings/getSystemSettings',
                    {'category': 'picture', 'keys': ['backlight']}).get('settings', {})
    inputs = fetch('inputs', 'com.webos.service.eim/getAllInputStatus').get('devices', [])
    volume = fetch('volume', 'audio/getVolume')
    volume = volume.get('volumeStatus', volume)
    sound = fetch('sound output', 'audio/getSoundOutput').get('soundOutput')
    power = fetch('power', 'com.webos.service.tvpower/power/getPowerState').get('state')
    app_id = fetch('current app', 'com.webos.applicationManager/getForegroundAppInfo').get('appId')

    wired = (net.get('wiredInfo') or {}).get('macAddress')
    wifi = (net.get('wifiInfo') or {}).get('macAddress')
    connection = None
    if tv.mac and wired and tv.mac.lower() == wired.lower():
        connection = 'Ethernet (wired)'
    elif tv.mac and wifi and tv.mac.lower() == wifi.lower():
        connection = 'Wi-Fi'

    inches = model('moduleInchType')
    display = DISPLAY_TYPES.get(model('displayType'), model('displayType'))
    maker = PANEL_MAKERS.get(model('moduleMakerType'), model('moduleMakerType'))
    firmware = nyx('firmwareVersion') or (f"{sw.get('major_ver')}.{sw.get('minor_ver')}" if sw.get('major_ver') else None)
    speakers = model('audioSpkWatt')
    volume_text = None
    if volume.get('volume') is not None:
        volume_text = f"{volume['volume']}" + (' (muted)' if volume.get('muteStatus') else '')

    sections = [
        _section('Device', [
            ('Brand', model('TVBrandName')),
            ('Manufacturer', model('TVManufacturer')),
            ('Model', system.get('modelName') or model('modelname')),
            ('Screen', f'{inches}" {display or ""}'.strip() if inches else display),
            ('Panel', ' · '.join(filter(None, [maker, model('moduleBackLightType') and f"{model('moduleBackLightType')}-lit backlight"]))),
            ('Serial number', model('serialnumber')),
            ('Name on the network', name),
        ]),
        _section('Software', [
            ('webOS', sw.get('product_name')),
            ('Firmware', firmware),
            ('Platform version', nyx('platformVersion')),
            ('Bootloader', (nyx('bootloaderVersion') or '').split('/')[0] or None),
            ('OTA ID', nyx('otaId') or sw.get('model_name')),
            ('Region', ' · '.join(filter(None, [sw.get('country'), sw.get('language_code')]))),
            ('Broadcast system', nyx('tvBroadcastSystem') or system.get('receiverType')),
        ]),
        _section('Picture & sound', [
            ('HDR', _yes_no(model('supportHDR')) if model('supportHDR') is not None else None),
            ('Dolby Vision', _yes_no(model('supportDolbyVisionHDR')) if model('supportDolbyVisionHDR') is not None else None),
            ('Variable refresh rate', _yes_no(model('supportVRR')) if model('supportVRR') is not None else None),
            ('Local dimming', _yes_no(model('supportLocalDimming')) if model('supportLocalDimming') is not None else None),
            ('Speakers', f'{speakers} · {model("soundModeType")}' if speakers and model('soundModeType') else speakers),
            ('Headphone output', _yes_no(model('supportHeadPhone')) if model('supportHeadPhone') is not None else None),
        ]),
        _section('Network', [
            ('IP address', tv.ip),
            ('Connected by', connection),
            ('Wired MAC', wired),
            ('Wi-Fi MAC', wifi),
            ('Wireless', (model('wifiType') or '').replace('WiFi_BT', 'Wi-Fi + Bluetooth') or None),
            ('Wake-on-LAN', _yes_no(model('supportWol')) if model('supportWol') is not None else None),
            ('Quick Start+', 'Supported' if model('instantBoot') == 'quickStartPlus' else None),
            ('USB ports', model('maxInputNumberUsb')),
        ]),
        _section('Inputs', [
            (d.get('label') or d.get('id'), 'Something connected' if d.get('connected') else 'Nothing connected')
            for d in inputs
        ]),
        _section('Right now', [
            ('Power', POWER.get(power, power)),
            ('On screen', tv.app_name(app_id) if app_id else None),
            ('Volume', volume_text),
            ('Sound output', SOUND_OUTPUTS.get(sound, sound)),
            ('Backlight', picture.get('backlight')),
        ]),
    ]
    return {'sections': [s for s in sections if s], 'errors': errors}
