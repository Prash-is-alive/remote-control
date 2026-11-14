// Live TV status pushed by the backend: now playing, volume/mute, screen, sleep timer.
import { api } from './api.js';
import { on } from './socket.js';
import { $, formatMinutes, setBanner } from './ui.js';

const listeners = new Set();
let status = { connected: false };
let sleepEndsAt = null;
let tick = null;

export const getStatus = () => status;
export const getSleepRemaining = () => (sleepEndsAt ? Math.max(0, (sleepEndsAt - Date.now()) / 1000) : null);
export const onStatus = fn => listeners.add(fn);

function apply(next) {
    status = next;
    sleepEndsAt = next.sleepRemaining != null ? Date.now() + next.sleepRemaining * 1000 : null;
    if (next.connected) setBanner(null);
    render();
    listeners.forEach(fn => fn(status));
}

function render() {
    const s = status;
    const live = s.connected && s.power !== 'off';

    $('nowBar').classList.toggle('live', live);
    $('nowTitle').textContent = !s.connected ? 'TV not connected'
        : s.power === 'off' ? 'TV is off'
        : s.appTitle || 'Home screen';

    const vol = $('volValue');
    vol.textContent = !live ? '' : s.muted ? 'Muted' : s.volume ?? '';
    vol.classList.toggle('muted', !!s.muted);
    document.querySelectorAll('.mute-btn').forEach(btn => {
        btn.classList.toggle('is-muted', !!s.muted);
        btn.querySelector('use').setAttribute('href', s.muted ? '#i-speaker-off' : '#i-speaker');
        btn.querySelector('.mid-label').textContent = s.muted ? 'MUTED' : 'MUTE';
        btn.setAttribute('aria-label', s.muted ? 'Unmute' : 'Mute');
    });

    const screenOff = s.power === 'screenOff';
    $('screenChip').hidden = !screenOff;
    $('screenToggle').querySelector('span').textContent = screenOff ? 'Screen on' : 'Screen off';
    renderSleep();

    $('connDot').classList.toggle('on', !!s.connected);
    $('connText').textContent = s.connected ? 'Connected' : 'Not connected';
}

function renderSleep() {
    const remaining = getSleepRemaining();
    $('sleepChip').hidden = remaining == null;
    if (remaining != null) $('sleepChipText').textContent = formatMinutes(remaining);
    clearInterval(tick);
    if (remaining != null) tick = setInterval(renderSleep, 15000);
}

export function initStatus() {
    on('status', apply);
    on('close', () => {
        status = { ...status, connected: false };
        setBanner('Backend not reachable on port 8000 · tap to retry', true);
        render();
    });
    // First paint before the socket connects.
    api('/tv/status').then(apply).catch(() => {});
}
