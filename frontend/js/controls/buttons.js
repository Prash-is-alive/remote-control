// Remote button presses and the press-and-hold behaviour shared by every repeating control.
import { api } from '../core/api.js';
import { send } from '../core/socket.js';
import { TV_OFF_MESSAGE, tvIsOff } from '../state/status.js';
import { haptic, toast } from '../ui/helpers.js';

/** Movement (px) after which a press counts as a slide or swipe and is cancelled. */
export const CANCEL_DISTANCE = 12;
const HOLD_DELAY = 420;
const HOLD_INTERVAL = 130;
/** Upper bound for a repeating hold, in case the browser never reports the finger lifting. */
const MAX_HOLD_MS = 10000;

/** Press a remote button: over the WebSocket when it's open, HTTP otherwise. */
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

// A page hidden mid-press (phone locked, app switched) may never receive pointerup,
// so every running hold is ended when that happens.
const activeHolds = new Set();
const endAllHolds = () => [...activeHolds].forEach(end => end());
document.addEventListener('visibilitychange', () => { if (document.hidden) endAllHolds(); });
window.addEventListener('blur', endAllHolds);
window.addEventListener('pagehide', endAllHolds);

/**
 * Start a press-and-hold: after `delay` ms `fire` runs, then repeats every `interval` ms,
 * for at most MAX_HOLD_MS. Pass `fire = null` for a press that never repeats.
 * `onEnd` runs once when the hold ends for any reason.
 * @returns {{ end(): void, readonly fired: boolean, readonly ended: boolean }}
 */
export function holdRepeat(fire, onEnd = () => {}, { delay = HOLD_DELAY, interval = HOLD_INTERVAL } = {}) {
    const started = Date.now();
    let fired = false;
    let ended = false;
    let timer = null;
    let repeat = null;

    const end = () => {
        if (ended) return;
        ended = true;
        clearTimeout(timer);
        clearInterval(repeat);
        activeHolds.delete(end);
        onEnd();
    };

    if (fire) {
        timer = setTimeout(() => {
            fired = true;
            fire();
            repeat = setInterval(() => (Date.now() - started > MAX_HOLD_MS ? end() : fire()), interval);
        }, delay);
    }
    activeHolds.add(end);
    return {
        end,
        get fired() { return fired; },
        get ended() { return ended; },
    };
}

/**
 * A button that repeats while held (channel, ◀ ▶). It highlights on touch-down but sends on lift,
 * so brushing it doesn't press it; sliding away cancels; holding still repeats.
 */
export function bindHold(el, fire) {
    let active = null; // { id, x, y, hold }

    const finish = commit => {
        if (!active) return;
        const { hold } = active;
        active = null;
        const tap = !hold.fired && !hold.ended;
        hold.end();
        if (commit && tap) fire();
    };

    el.addEventListener('pointerdown', e => {
        if (e.button > 0) return;
        e.preventDefault();
        finish(false);
        el.classList.add('held');
        active = { id: e.pointerId, x: e.clientX, y: e.clientY, hold: holdRepeat(fire, () => el.classList.remove('held')) };
    });
    el.addEventListener('pointermove', e => {
        if (active && e.pointerId === active.id
            && Math.hypot(e.clientX - active.x, e.clientY - active.y) > CANCEL_DISTANCE) finish(false);
    });
    el.addEventListener('pointerup', () => finish(true));
    el.addEventListener('pointerleave', () => finish(false));
    el.addEventListener('pointercancel', () => finish(false));
    el.addEventListener('contextmenu', e => e.preventDefault());
}
