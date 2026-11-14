// Volume rocker that doubles as a slider.
//   tap + / −        one step on release; hold to repeat
//   press and drag   slide the volume. The fill follows the finger 1:1 relative to where it started
//                    (touching the middle never jumps to 50) and resists past 0 and 100.
// While sliding, the newest level is sent at most every 60 ms, plus once on release, and live status
// updates are ignored so the number doesn't fight the finger.
import { api } from '../core/api.js';
import { send } from '../core/socket.js';
import { getStatus, onStatus, TV_OFF_MESSAGE, tvIsOff } from '../state/status.js';
import { $, haptic, toast } from '../ui/helpers.js';
import { holdRepeat, press } from './buttons.js';

const DRAG_THRESHOLD = 8;  // px before a press becomes a slide
const SEND_EVERY = 60;     // ms between volume messages while sliding
const SETTLE_AFTER = 700;  // ms after release before live status may move the slider again

let level = 0;             // what the slider shows, 0-100
let scrubbing = false;
let settleUntil = 0;

const clamp = value => Math.max(0, Math.min(100, Math.round(value)));
const stepKey = step => (step > 0 ? 'VOLUMEUP' : 'VOLUMEDOWN');

function render() {
    const rocker = $('volRocker');
    rocker.style.setProperty('--level', String(level / 100));
    rocker.setAttribute('aria-valuenow', String(Math.round(level)));
    if (scrubbing) $('volValue').textContent = String(Math.round(level));
}

/** Rubber-band resistance for values dragged past 0 or 100. */
function resist(value) {
    const over = value > 100 ? value - 100 : value < 0 ? value : 0;
    if (!over) return value;
    const sign = Math.sign(over);
    const dist = Math.abs(over);
    return (sign > 0 ? 100 : 0) + sign * (dist * 0.55 * 10) / (10 + 0.55 * dist);
}

let lastSent = -1;
let lastSentAt = 0;
let pendingSend = null;

function sendLevel(value, final = false) {
    const target = clamp(value);
    const flush = () => {
        pendingSend = null;
        if (target === lastSent) return;
        lastSent = target;
        lastSentAt = performance.now();
        if (!send(`v ${target}`)) api('/tv/volume', { method: 'POST', body: { volume: target } }).catch(() => {});
    };
    clearTimeout(pendingSend);
    const wait = SEND_EVERY - (performance.now() - lastSentAt);
    if (final || wait <= 0) flush();
    else pendingSend = setTimeout(flush, wait);
}

function initRocker() {
    const rocker = $('volRocker');
    let gesture = null; // { id, startY, startLevel, height, button, step, hold, lastTick }

    const stopScrub = () => {
        scrubbing = false;
        rocker.classList.remove('scrubbing');
        level = clamp(level);
        render();
        sendLevel(level, true);
    };

    /** End the current press. `released` is true for a real finger lift (a tap may then step). */
    const finish = released => {
        if (!gesture) return;
        const g = gesture;
        gesture = null;
        const tap = g.button && !g.hold.fired && !g.hold.ended && !scrubbing;
        g.hold.end();
        if (scrubbing) {
            stopScrub();
            if (released) {
                settleUntil = performance.now() + SETTLE_AFTER;
                $('volValue').textContent = String(level);
            }
        } else if (released && tap) {
            press(stepKey(g.step));
        }
    };

    rocker.addEventListener('pointerdown', e => {
        if (e.button > 0) return;
        e.preventDefault();
        if (tvIsOff()) {
            toast(TV_OFF_MESSAGE);
            return;
        }
        finish(false);
        rocker.setPointerCapture(e.pointerId);
        const button = e.target.closest('[data-vol-step]');
        const step = button ? Number(button.dataset.volStep) : 0;
        button?.classList.add('pressed');
        gesture = {
            id: e.pointerId,
            startY: e.clientY,
            startLevel: level,
            height: rocker.getBoundingClientRect().height,
            button,
            step,
            lastTick: Math.round(level / 10),
            hold: holdRepeat(button ? () => press(stepKey(step)) : null, () => button?.classList.remove('pressed')),
        };
    });

    rocker.addEventListener('pointermove', e => {
        if (!gesture || e.pointerId !== gesture.id || gesture.hold.fired) return;
        const dy = e.clientY - gesture.startY;
        if (!scrubbing) {
            if (Math.abs(dy) < DRAG_THRESHOLD) return;
            scrubbing = true;
            gesture.hold.end(); // a slide, not a press: no step and no repeat
            rocker.classList.add('scrubbing');
            haptic(6);
        }
        // The rocker's full height is the full 0-100 range, so the fill edge stays under the finger.
        level = resist(gesture.startLevel - (dy / gesture.height) * 100);
        render();
        const target = clamp(level);
        const tick = Math.round(target / 10);
        if (tick !== gesture.lastTick) {
            gesture.lastTick = tick;
            haptic(4);
        }
        sendLevel(target);
    });

    rocker.addEventListener('pointerup', e => { if (gesture?.id === e.pointerId) finish(true); });
    rocker.addEventListener('pointercancel', e => { if (gesture?.id === e.pointerId) finish(false); });
    rocker.addEventListener('contextmenu', e => e.preventDefault());

    // Keyboard activation (Enter/Space) of the + / − buttons; pointer clicks are handled above.
    rocker.querySelectorAll('[data-vol-step]').forEach(btn => btn.addEventListener('click', e => {
        if (e.detail === 0) press(stepKey(Number(btn.dataset.volStep)));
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
    const { volume } = getStatus();
    if (volume != null) {
        level = volume;
        render();
    }
}
