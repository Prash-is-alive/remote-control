// Volume rocker that is also a slider.
//   tap + / −            one step, on release (hold to repeat)
//   press and drag       slide the volume: the fill follows the finger 1:1, relative to where it was
//                        (touching the middle never jumps to 50), resisting at 0 and 100
// While sliding, the newest level goes out at most every 60 ms ("v N" on the socket) plus once on release.
// Live status updates are ignored mid-drag so the number doesn't fight the finger.
import { api } from './api.js';
import { MAX_HOLD_MS, press, trackHold } from './remote.js';
import { send } from './socket.js';
import { getStatus, onStatus, TV_OFF_MESSAGE, tvIsOff } from './status.js';
import { $, haptic, toast } from './ui.js';

const DRAG_THRESHOLD = 8;   // px of vertical movement before a press becomes a slide
const HOLD_DELAY = 420;     // ms before a held + / − starts repeating
const HOLD_REPEAT = 130;
const SEND_EVERY = 60;      // ms between volume messages while sliding
const SETTLE_AFTER = 700;   // ms after release before live status may move the slider again

let level = 0;              // what the slider shows (0-100)
let scrubbing = false;
let settleUntil = 0;

function render() {
    const rocker = $('volRocker');
    rocker.style.setProperty('--level', String(level / 100));
    rocker.setAttribute('aria-valuenow', String(Math.round(level)));
    if (scrubbing) $('volValue').textContent = String(Math.round(level));
}

/** Edge resistance for values pushed past 0 or 100 (Apple's rubber-band), in volume units. */
function resist(value) {
    const over = value > 100 ? value - 100 : value < 0 ? value : 0;
    if (!over) return value;
    const sign = Math.sign(over);
    const dist = Math.abs(over);
    return (sign > 0 ? 100 : 0) + sign * (dist * 0.55 * 10) / (10 + 0.55 * dist);
}

let lastSent = -1;
let lastSentAt = 0;
let pendingTimer = null;
function sendLevel(value, final = false) {
    const target = Math.max(0, Math.min(100, Math.round(value)));
    const flush = () => {
        pendingTimer = null;
        if (target === lastSent) return;
        lastSent = target;
        lastSentAt = performance.now();
        if (!send(`v ${target}`)) api('/tv/volume', { method: 'POST', body: { volume: target } }).catch(() => {});
    };
    clearTimeout(pendingTimer);
    const wait = SEND_EVERY - (performance.now() - lastSentAt);
    if (final || wait <= 0) flush();
    else pendingTimer = setTimeout(flush, wait);
}

function initRocker() {
    const rocker = $('volRocker');
    let gesture = null;

    const clearHold = () => {
        if (!gesture) return;
        clearTimeout(gesture.holdTimer);
        clearInterval(gesture.repeat);
    };

    rocker.addEventListener('pointerdown', e => {
        if (e.button > 0) return;
        e.preventDefault();
        if (tvIsOff()) {
            toast(TV_OFF_MESSAGE);
            return;
        }
        if (gesture) endGesture(); // a second touch ends the first rather than orphaning its timers
        rocker.setPointerCapture(e.pointerId);
        const button = e.target.closest('[data-vol-step]');
        button?.classList.add('pressed'); // feedback the moment the finger lands
        gesture = {
            id: e.pointerId,
            startY: e.clientY,
            startLevel: level,
            height: rocker.getBoundingClientRect().height,
            button,
            step: button ? Number(button.dataset.volStep) : 0,
            held: false,
            lastTick: Math.round(level / 10),
        };
        const g = gesture;
        g.untrack = trackHold(() => { if (gesture === g) endGesture(); }); // page hidden mid-press
        if (button) {
            const started = Date.now();
            g.holdTimer = setTimeout(() => {
                if (gesture !== g) return;
                g.held = true;
                const fire = () => press(g.step > 0 ? 'VOLUMEUP' : 'VOLUMEDOWN');
                fire();
                g.repeat = setInterval(() => {
                    if (gesture !== g || Date.now() - started > MAX_HOLD_MS) return endGesture();
                    fire();
                }, HOLD_REPEAT);
            }, HOLD_DELAY);
        }
    });

    /** End the current press without sending anything (cancel, page hidden, safety limit). */
    function endGesture() {
        if (!gesture) return;
        clearHold();
        gesture.untrack?.();
        gesture.button?.classList.remove('pressed');
        if (scrubbing) {
            scrubbing = false;
            rocker.classList.remove('scrubbing');
            level = Math.max(0, Math.min(100, Math.round(level)));
            render();
            sendLevel(level, true);
        }
        gesture = null;
    }

    rocker.addEventListener('pointermove', e => {
        if (!gesture || e.pointerId !== gesture.id || gesture.held) return;
        const dy = e.clientY - gesture.startY;
        if (!scrubbing) {
            if (Math.abs(dy) < DRAG_THRESHOLD) return;
            scrubbing = true; // it's a slide, not a tap
            clearHold();
            gesture.button?.classList.remove('pressed');
            rocker.classList.add('scrubbing');
            haptic(6);
        }
        // 1:1 — the rocker's full height is the full 0-100 range, so the fill edge stays under the finger.
        const raw = gesture.startLevel - (dy / gesture.height) * 100;
        level = resist(raw);
        render();
        const clamped = Math.max(0, Math.min(100, Math.round(level)));
        const tick = Math.round(clamped / 10);
        if (tick !== gesture.lastTick) { // a light tick every 10 steps and at the ends
            gesture.lastTick = tick;
            haptic(4);
        }
        sendLevel(clamped);
    });

    const end = e => {
        if (!gesture || e.pointerId !== gesture.id) return;
        clearHold();
        gesture.untrack?.();
        gesture.button?.classList.remove('pressed');
        if (scrubbing) {
            scrubbing = false;
            level = Math.max(0, Math.min(100, Math.round(level))); // settle back inside the range
            rocker.classList.remove('scrubbing');
            render();
            sendLevel(level, true);
            settleUntil = performance.now() + SETTLE_AFTER;
            $('volValue').textContent = String(level);
        } else if (gesture.button && !gesture.held && e.type === 'pointerup') {
            press(gesture.step > 0 ? 'VOLUMEUP' : 'VOLUMEDOWN'); // a tap: act on release
        }
        gesture = null;
    };
    rocker.addEventListener('pointerup', end);
    rocker.addEventListener('pointercancel', end);
    rocker.addEventListener('contextmenu', e => e.preventDefault());

    // Keyboard users: the + / − buttons still work with Enter/Space (pointer clicks are handled above).
    rocker.querySelectorAll('[data-vol-step]').forEach(btn => btn.addEventListener('click', e => {
        if (e.detail === 0) press(Number(btn.dataset.volStep) > 0 ? 'VOLUMEUP' : 'VOLUMEDOWN');
    }));
}

export function initVolume() {
    initRocker();
    onStatus(s => {
        $('volRocker').classList.toggle('muted', !!s.muted);
        if (scrubbing || performance.now() < settleUntil || s.volume == null) return;
        level = s.volume;
        render();
    });
    const s = getStatus();
    if (s.volume != null) {
        level = s.volume;
        render();
    }
}
