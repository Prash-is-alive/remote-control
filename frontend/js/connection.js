// One owner for the connection banner, so it never flickers between messages.
//   all good                       -> no banner
//   brief hiccup (< 0.7 s)         -> no banner (e.g. reopening the app: iOS drops sockets in the background)
//   still reconnecting             -> "Connecting…" with a spinner
//   failing for 8 s, or TV refused -> generic error, tap to retry (details in Settings)
import { api } from './api.js';
import { showPairing } from './pairing.js';
import { connectSocket, on } from './socket.js';
import { $, setBanner } from './ui.js';

const SHOW_SPINNER_AFTER = 700;
const GIVE_UP_AFTER = 8000;
const SLOW_TV_HINT_AFTER = 3000;

const state = {
    socket: false,        // WebSocket to the backend is open
    tv: null,             // backend reports it's connected to the TV (null = not known yet)
    tvOff: false,         // backend reports the TV is off/unreachable: a normal state, not an error
    paired: null,         // false until the TV has accepted this remote ("Allow" prompt); null = not known yet
    tvConnecting: false,  // a /tv/connect request is in flight
    tvFailed: false,      // the last /tv/connect failed
    detail: '',           // reason shown in Settings
    failingSince: Date.now(),
};
let timer = null;

function render() {
    clearTimeout(timer);
    // Healthy: backend reachable and either talking to the TV or knowing it's off
    // (the now-bar then says "TV is off"; the power button wakes it).
    // Not paired (first run, or after Unpair): don't pop a prompt on the TV by surprise; offer pairing.
    if (state.socket && state.paired === false && !state.tvConnecting) {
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
    if (elapsed >= SHOW_SPINNER_AFTER) {
        const waitingOnTv = state.socket && state.tvConnecting && !state.paired && elapsed >= SLOW_TV_HINT_AFTER;
        setBanner(waitingOnTv ? 'Connecting… press "Allow" on the TV if it asks' : 'Connecting…', 'loading');
    }
    // Re-check as time passes (spinner, hint, give up).
    timer = setTimeout(render, elapsed < SHOW_SPINNER_AFTER ? SHOW_SPINNER_AFTER - elapsed : 500);
}

function setDetail(text) {
    state.detail = text;
    const el = $('connSub');
    if (el) el.textContent = text;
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

/** Banner tap / Settings "Reconnect". */
export function retry() {
    if (state.socket && state.paired === false) {
        showPairing();
        return;
    }
    state.tvFailed = false;
    state.failingSince = Date.now();
    connectSocket();
    if (state.socket) connectTV();
    render();
}

export function initConnection() {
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
        if (s.connected || state.tvOff) state.tvFailed = false; // known state: nothing to report
        // Not connected and not known to be off: ask the backend to connect
        // (the first time, this shows the pairing prompt on the TV).
        if (s.paired !== false && !s.connected && !state.tvOff && !state.tvConnecting && !state.tvFailed) connectTV();
        render();
    });
    render();
    connectSocket();
}
