"""HTTP + WebSocket API used by the web app. All routes live under /api."""

from datetime import datetime

from flask import Blueprint, jsonify, request
from flask_sock import Sock

from . import config
from .tv import LGWebOSTV

api = Blueprint('api', __name__, url_prefix='/api')
sock = Sock()

tv = LGWebOSTV(config.TV_IP, config.TV_PORT, config.TV_MAC, config.TV_KEY_FILE)

# Last known values reported by /api/tv/status
tv_state = {
    'connected': False,
    'power': False,
    'volume': 50,
    'channel': 1,
    'app': 'unknown'
}

# Remote buttons the web app may press directly
ALLOWED_BUTTONS = {
    'UP', 'DOWN', 'LEFT', 'RIGHT', 'ENTER', 'BACK', 'HOME', 'MENU', 'EXIT', 'INFO',
    'MUTE', 'VOLUMEUP', 'VOLUMEDOWN', 'CHANNELUP', 'CHANNELDOWN',
    'PLAY', 'PAUSE', 'STOP', 'REWIND', 'FASTFORWARD',
    'RED', 'GREEN', 'YELLOW', 'BLUE', 'ASTERISK', 'CC', 'DASH', 'GUIDE', 'LIST',
    '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
}


@api.route('/health', methods=['GET'])
def health():
    """Health check endpoint"""
    return jsonify({
        'status': 'ok',
        'timestamp': datetime.now().isoformat(),
        'tv': {'connected': tv.connected, 'paired': bool(tv.client_key)},
    })

# -------- TV Routes --------

def tv_error():
    return jsonify({'status': 'error', 'message': tv.last_error or 'TV command failed'}), 500

def tv_ok(**extra):
    return jsonify({'status': 'success', **extra})

@api.route('/tv/connect', methods=['GET'])
def tv_connect():
    """Connect to TV (shows a pairing prompt on the TV the first time)"""
    if tv.connected or tv.connect():
        tv_state['connected'] = True
        return jsonify({'status': 'connected'})
    tv_state['connected'] = False
    return tv_error()

@api.route('/tv/status', methods=['GET'])
def tv_status():
    """Get TV status"""
    tv_state['connected'] = tv.connected
    return jsonify(tv_state)

@api.route('/tv/power', methods=['POST'])
def tv_power():
    """Toggle TV power (off via websocket, on via Wake-on-LAN)"""
    on = tv.power_toggle()
    if on is None:
        return tv_error()
    tv_state['power'] = on
    return tv_ok(power=on)

@api.route('/tv/volume', methods=['POST'])
def tv_volume():
    """Set volume"""
    volume = (request.get_json(silent=True) or {}).get('volume', 50)
    if tv.set_volume(volume):
        tv_state['volume'] = volume
        return tv_ok(volume=volume)
    return tv_error()

@api.route('/tv/volume/up', methods=['POST'])
def tv_volume_up():
    """Increase volume"""
    if tv.volume_up():
        tv_state['volume'] = min(100, tv_state['volume'] + 1)
        return tv_ok(volume=tv_state['volume'])
    return tv_error()

@api.route('/tv/volume/down', methods=['POST'])
def tv_volume_down():
    """Decrease volume"""
    if tv.volume_down():
        tv_state['volume'] = max(0, tv_state['volume'] - 1)
        return tv_ok(volume=tv_state['volume'])
    return tv_error()

@api.route('/tv/channel/up', methods=['POST'])
def tv_channel_up():
    return tv_ok() if tv.channel_up() else tv_error()

@api.route('/tv/channel/down', methods=['POST'])
def tv_channel_down():
    return tv_ok() if tv.channel_down() else tv_error()

@api.route('/tv/navigate', methods=['POST'])
def tv_navigate():
    """Navigate (up, down, left, right)"""
    direction = (request.get_json(silent=True) or {}).get('direction')
    return tv_ok() if tv.navigate(direction) else tv_error()

@api.route('/tv/enter', methods=['POST'])
def tv_enter():
    return tv_ok() if tv.enter() else tv_error()

@api.route('/tv/home', methods=['POST'])
def tv_home():
    return tv_ok() if tv.home() else tv_error()

@api.route('/tv/menu', methods=['POST'])
def tv_menu():
    return tv_ok() if tv.menu() else tv_error()

@api.route('/tv/back', methods=['POST'])
def tv_back():
    return tv_ok() if tv.back() else tv_error()

@api.route('/tv/text', methods=['POST'])
def tv_text():
    """Send text to the focused input on the TV"""
    text = (request.get_json(silent=True) or {}).get('text', '')
    return tv_ok() if tv.type_text(text) else tv_error()

@api.route('/tv/app/launch', methods=['POST'])
def tv_launch_app():
    """Launch app by friendly name ({"app": "netflix"}) or exact TV app id ({"id": "com.zee5.app"})"""
    data = request.get_json(silent=True) or {}
    if data.get('id'):
        ok, label = tv.launch_app_id(data['id']), data['id']
    else:
        ok, label = tv.launch_app(data.get('app', '')), data.get('app', '')
    if ok:
        tv_state['app'] = label
        return tv_ok(app=label)
    return tv_error()

@api.route('/tv/apps', methods=['GET'])
def tv_apps():
    """List installed apps plus the app currently on screen"""
    try:
        apps = tv.list_apps()
    except Exception as e:
        tv.last_error = str(e)
        return tv_error()
    return jsonify({'status': 'success', 'apps': apps, 'foreground': tv.foreground_app()})

@api.route('/tv/icon/<path:app_id>', methods=['GET'])
def tv_icon(app_id):
    """Proxy an app icon from the TV"""
    try:
        data, content_type = tv.fetch_icon(app_id)
    except Exception as e:
        return jsonify({'status': 'error', 'message': str(e)}), 404
    return data, 200, {'Content-Type': content_type, 'Cache-Control': 'public, max-age=86400'}


@api.route('/tv/inputs', methods=['GET'])
def tv_inputs():
    """List external inputs (HDMI 1, AV, ...) plus the app currently on screen"""
    try:
        inputs = tv.list_inputs()
    except Exception as e:
        tv.last_error = str(e)
        return tv_error()
    return jsonify({'status': 'success', 'inputs': inputs, 'foreground': tv.foreground_app()})

@api.route('/tv/input', methods=['POST'])
def tv_switch_input():
    """Switch input: {"id": "HDMI_1"}"""
    input_id = (request.get_json(silent=True) or {}).get('id', '')
    return tv_ok(input=input_id) if tv.switch_input(input_id) else tv_error()

# -------- Low-latency WebSocket (touchpad) --------

@sock.route('/api/tv/ws')
def tv_ws(ws):
    """One persistent socket for the touchpad, so moves don't pay HTTP overhead.

    Messages (text):  "m dx dy" move · "s dx dy" scroll · "c" click · "b NAME" button
    Replies only on error: "e <message>"
    """
    while True:
        msg = ws.receive()
        if msg is None:
            break
        parts = msg.split()
        if not parts:
            continue
        try:
            kind = parts[0]
            if kind == 'm':
                tv.mouse_move(max(-500, min(500, int(parts[1]))), max(-500, min(500, int(parts[2]))))
            elif kind == 's':
                tv.mouse_scroll(max(-200, min(200, int(parts[1]))), max(-200, min(200, int(parts[2]))))
            elif kind == 'c':
                tv.mouse_click()
            elif kind == 'b' and len(parts) > 1 and parts[1].upper() in ALLOWED_BUTTONS:
                tv.button(parts[1].upper())
            elif kind == 'p':
                ws.send('p')  # ping for latency checks
        except Exception as e:
            ws.send(f'e {e}')

@api.route('/tv/button', methods=['POST'])
def tv_button():
    """Press any allowed remote button: {"name": "MUTE"}"""
    name = str((request.get_json(silent=True) or {}).get('name', '')).upper()
    if name not in ALLOWED_BUTTONS:
        return jsonify({'status': 'error', 'message': f'Unknown button: {name}'}), 400
    return tv_ok() if tv._safe(tv.button, name) else tv_error()

# -------- Touchpad (mouse) Routes --------

@api.route('/tv/mouse/move', methods=['POST'])
def tv_mouse_move():
    data = request.get_json(silent=True) or {}
    dx = max(-500, min(500, int(data.get('dx', 0))))
    dy = max(-500, min(500, int(data.get('dy', 0))))
    return tv_ok() if tv._safe(tv.mouse_move, dx, dy) else tv_error()

@api.route('/tv/mouse/click', methods=['POST'])
def tv_mouse_click():
    return tv_ok() if tv._safe(tv.mouse_click) else tv_error()

@api.route('/tv/mouse/scroll', methods=['POST'])
def tv_mouse_scroll():
    data = request.get_json(silent=True) or {}
    dx = max(-200, min(200, int(data.get('dx', 0))))
    dy = max(-200, min(200, int(data.get('dy', 0))))
    return tv_ok() if tv._safe(tv.mouse_scroll, dx, dy) else tv_error()
