// Owns the connection banner so it never flickers between messages:
//   connected, or TV known to be off   no banner
//   not paired                         "Not paired · tap to pair"
//   brief hiccup (< 0.7 s)             no banner (iOS drops sockets while the app is in the background)
//   still reconnecting                 "Connecting…" with a spinner
//   failing for 8 s, or TV refused     generic error, tap to retry (the reason is shown in Settings)
import { api } from '../core/api.js';
import { connectSocket, on } from '../core/socket.js';
import { $, setBanner } from '../ui/helpers.js';

const SHOW_SPINNER_AFTER = 700;
const GIVE_UP_AFTER = 8000;

const state = {
    socket: false,        // WebSocket to the backend is open
    tv: null,             // backend is connected to the TV (null: not known yet)
    tvOff: false,         // backend reports the TV off or unreachable: a normal state, not an error
    paired: null,         // the TV has accepted this remote (null: not known yet)
    tvConnecting: false,  // a /tv/connect request is in flight
    tvFailed: false,      // the last /tv/connect failed
    failingSince: Date.now(),
};
let timer = null;
let onNeedPairing = () => {};

const setDetail = text => { $('connSub').textContent = text; };

function render() {
    clearTimeout(timer);
    if (state.socket && state.paired === false && !state.tvConnecting) {
        // Never pop a pairing prompt on the TV by surprise: pairing starts from Settings.
        state.failingSince = null;
        setBanner('Not paired with the TV · tap to pair', 'action');
        setDetail('');
        return;
    }
    if (state.socket && (state.tv === true || (state.tvOff && !state.tvConnecting))) {
        state.failingSince = null;
        setBanner(null);
        setDetail('');
        return;
    }
    state.failingSince ??= Date.now();
    const elapsed = Date.now() - state.failingSince;

    if (state.tvFailed || (!state.socket && elapsed >= GIVE_UP_AFTER)) {
        if (!state.socket) setDetail('Remote server not reachable on port 8000');
        setBanner("Couldn't connect · tap to try again", 'error');
        return;
    }
    if (elapsed >= SHOW_SPINNER_AFTER) setBanner('Connecting…', 'loading');
    timer = setTimeout(render, elapsed < SHOW_SPINNER_AFTER ? SHOW_SPINNER_AFTER - elapsed : 500);
}

async function connectTV() {
    if (state.tvConnecting) return;
    state.tvConnecting = true;
    state.tvFailed = false;
    render();
    try {
        await api('/tv/connect');
        state.tv = true;
    } catch (e) {
        state.tvFailed = true;
        setDetail(e.message);
    } finally {
        state.tvConnecting = false;
        render();
    }
}

/** Banner tap or Settings → Reconnect. */
export function retry() {
    if (state.socket && state.paired === false) {
        onNeedPairing();
        return;
    }
    state.tvFailed = false;
    state.failingSince = Date.now();
    connectSocket();
    if (state.socket) connectTV();
    render();
}

/** @param {{ onNeedPairing?: () => void }} options  called when the user taps "Not paired" */
export function initConnection(options = {}) {
    onNeedPairing = options.onNeedPairing ?? onNeedPairing;
    on('open', () => {
        state.socket = true;
        render();
    });
    on('close', () => {
        state.socket = false;
        render();
    });
    on('status', s => {
        state.tv = !!s.connected;
        state.tvOff = !s.connected && s.power === 'off';
        state.paired = s.paired !== false;
        if (s.connected || state.tvOff) state.tvFailed = false;
        // Paired but not connected, and not known to be off: ask the backend to connect.
        if (state.paired && !s.connected && !state.tvOff && !state.tvConnecting && !state.tvFailed) connectTV();
        render();
    });
    render();
    connectSocket();
}
