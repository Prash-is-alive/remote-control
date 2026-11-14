// Buttons, power and screen.
import { api } from './api.js';
import { send } from './socket.js';
import { TV_OFF_MESSAGE, tvIsOff } from './status.js';
import { haptic, toast } from './ui.js';

/** Press a remote button. Uses the WebSocket when open, HTTP otherwise. */
export async function press(name) {
    haptic();
    if (tvIsOff()) {
        toast(TV_OFF_MESSAGE);
        return;
    }
    if (send(`b ${name}`)) return;
    try {
        await api('/tv/button', { method: 'POST', body: { name } });
    } catch (e) {
        toast(e.message);
    }
}

/** Movement (px) after which a press counts as a slide/swipe and is cancelled instead of sent. */
export const CANCEL_DISTANCE = 12;
const HOLD_DELAY = 420;
const HOLD_REPEAT = 130;
/** A held button never repeats longer than this, even if the browser never reports the finger lifting. */
export const MAX_HOLD_MS = 10000;

// Every active hold registers its stop function here. If the page is hidden or loses focus mid-press
// (phone locked, app switched), the browser may never send pointerup: stop everything instead.
const activeHolds = new Set();
export function trackHold(stop) {
    activeHolds.add(stop);
    return () => activeHolds.delete(stop);
}
export function stopAllHolds() {
    [...activeHolds].forEach(stop => stop());
}
document.addEventListener('visibilitychange', () => { if (document.hidden) stopAllHolds(); });
window.addEventListener('blur', stopAllHolds);
window.addEventListener('pagehide', stopAllHolds);

/**
 * A remote button that repeats while held (volume, channel, ◀ ▶).
 * Highlights on touch-down but sends on lift, so brushing or gripping the phone doesn't press it,
 * and sliding the finger away cancels. Held still for 420 ms, it fires and then repeats.
 */
export function bindHold(el, fire) {
    let press = null;
    const stop = (send = false) => {
        if (!press) return;
        const ended = press;
        press = null;
        clearTimeout(ended.delay);
        clearInterval(ended.repeat);
        ended.untrack();
        if (send && !ended.fired) fire(); // a tap: commit on lift
        el.classList.remove('held');
    };
    el.addEventListener('pointerdown', e => {
        if (e.button > 0) return;
        e.preventDefault();
        stop(); // a second touch ends the first hold rather than orphaning its timers
        el.classList.add('held');
        const current = { id: e.pointerId, x: e.clientX, y: e.clientY, fired: false, started: Date.now() };
        current.untrack = trackHold(() => { if (press === current) stop(); });
        // Timers act on `current`, never on whatever `press` points to later.
        current.delay = setTimeout(() => {
            if (press !== current) return;
            current.fired = true;
            fire();
            current.repeat = setInterval(() => {
                if (press !== current || Date.now() - current.started > MAX_HOLD_MS) return stop();
                fire();
            }, HOLD_REPEAT);
        }, HOLD_DELAY);
        press = current;
    });
    el.addEventListener('pointermove', e => {
        if (press && e.pointerId === press.id && Math.hypot(e.clientX - press.x, e.clientY - press.y) > CANCEL_DISTANCE) stop();
    });
    el.addEventListener('pointerup', () => stop(true));
    el.addEventListener('pointerleave', () => stop());
    el.addEventListener('pointercancel', () => stop());
    el.addEventListener('contextmenu', e => e.preventDefault());
}

export async function togglePower() {
    haptic(15);
    try {
        const { power } = await api('/tv/power', { method: 'POST' });
        toast(power ? 'Wake signal sent' : 'Turning the TV off');
    } catch (e) {
        toast(e.message);
    }
}

export async function setScreen(on) {
    haptic();
    try {
        await api('/tv/screen', { method: 'POST', body: { on } });
        toast(on ? 'Screen on' : 'Screen off · sound keeps playing');
    } catch (e) {
        toast(e.message);
    }
}
