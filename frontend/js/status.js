// Live TV status pushed by the backend: now playing, volume/mute, screen, sleep timer.
import { api } from './api.js';
import { on } from './socket.js';
import { $, formatMinutes } from './ui.js';

const listeners = new Set();
let status = { connected: null }; // null = no status from the backend yet
let sleepEndsAt = null;
let tick = null;

export const getStatus = () => status;
/** The backend says the TV is off (or unreachable). Controls then explain instead of erroring. */
export const tvIsOff = () => status.connected === false && status.power === 'off';
export const TV_OFF_MESSAGE = 'The TV is off · press power to turn it on';
export const getSleepRemaining = () => (sleepEndsAt ? Math.max(0, (sleepEndsAt - Date.now()) / 1000) : null);
export const onStatus = fn => listeners.add(fn);

function apply(next) {
    status = next;
    sleepEndsAt = next.sleepRemaining != null ? Date.now() + next.sleepRemaining * 1000 : null;
    render();
    listeners.forEach(fn => fn(status));
}

function render() {
    const s = status;
    const live = s.connected && s.power !== 'off';

    $('nowBar').classList.toggle('live', live);
    $('nowTitle').textContent = s.connected == null ? 'Connecting…'
        : s.paired === false ? 'Not paired with the TV'
        : s.power === 'off' ? 'TV is off · press power to turn it on'
        : !s.connected ? 'TV not connected'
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
    $('screenMenuTitle').textContent = screenOff ? 'Screen on' : 'Screen off';
    $('screenMenuSub').textContent = screenOff ? 'The screen is off · tap to turn it on' : 'Picture off, sound keeps playing';
    $('screenMenuSub').classList.toggle('on', screenOff);
    renderSleep();

    $('connDot').classList.toggle('on', !!s.connected);
    $('connText').textContent = s.connected ? 'Connected' : 'Not connected';
}

function renderSleep() {
    const remaining = getSleepRemaining();
    $('sleepChip').hidden = remaining == null;
    if (remaining != null) $('sleepChipText').textContent = formatMinutes(remaining);
    $('sleepMenuSub').textContent = remaining == null ? 'Off' : `Turns off in ${formatMinutes(remaining)}`;
    $('sleepMenuSub').classList.toggle('on', remaining != null);
    clearInterval(tick);
    if (remaining != null) tick = setInterval(renderSleep, 15000);
}

export function initStatus() {
    on('status', apply);
    on('close', () => {
        status = { ...status, connected: null }; // unknown until the socket is back
        render();
    });
    // First paint before the socket connects.
    api('/tv/status').then(apply).catch(() => {});
}
