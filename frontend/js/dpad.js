// Round arrow pad: the whole circle is split into four sectors around a central OK key.
//
// A key highlights the moment a finger lands but is only sent when the finger lifts, so a touch
// that is really the start of a swipe never presses anything (OK in particular would open whatever
// is highlighted on the TV). Horizontal swipes are left to the browser (touch-action: pan-x), which
// switches pages and cancels the press; sliding off a key cancels it too. Arrows held still repeat.
import { CANCEL_DISTANCE, MAX_HOLD_MS, press, trackHold } from './remote.js';
import { $ } from './ui.js';

const KEYS = { up: 'UP', down: 'DOWN', left: 'LEFT', right: 'RIGHT', ok: 'ENTER' };
const HOLD_DELAY = 450;
const HOLD_REPEAT = 140;

export function initDpad() {
    const pad = $('dpad');
    let current = null; // { id, zone, x, y, fired, delay, repeat }

    const zoneAt = e => {
        const r = pad.getBoundingClientRect();
        const x = e.clientX - (r.left + r.width / 2);
        const y = e.clientY - (r.top + r.height / 2);
        if (Math.hypot(x, y) < r.width * 0.18) return 'ok';
        return Math.abs(x) > Math.abs(y) ? (x > 0 ? 'right' : 'left') : (y > 0 ? 'down' : 'up');
    };

    const stop = (send = false) => {
        if (!current) return;
        const ended = current;
        current = null;
        clearTimeout(ended.delay);
        clearInterval(ended.repeat);
        ended.untrack();
        if (send && !ended.fired) press(KEYS[ended.zone]); // a tap: commit on lift
        delete pad.dataset.pressed;
    };

    pad.addEventListener('pointerdown', e => {
        if (e.button > 0) return;
        stop(); // a second touch ends the first press rather than orphaning its timers
        const zone = zoneAt(e);
        const hold = { id: e.pointerId, zone, x: e.clientX, y: e.clientY, fired: false, started: Date.now() };
        hold.untrack = trackHold(() => { if (current === hold) stop(); });
        pad.dataset.pressed = zone; // feedback on touch-down
        if (zone !== 'ok') {
            hold.delay = setTimeout(() => {
                if (current !== hold) return;
                hold.fired = true;
                press(KEYS[zone]);
                hold.repeat = setInterval(() => {
                    if (current !== hold || Date.now() - hold.started > MAX_HOLD_MS) return stop();
                    press(KEYS[zone]);
                }, HOLD_REPEAT);
            }, HOLD_DELAY);
        }
        current = hold;
    });
    pad.addEventListener('pointermove', e => {
        if (current && e.pointerId === current.id &&
            Math.hypot(e.clientX - current.x, e.clientY - current.y) > CANCEL_DISTANCE) stop();
    });
    pad.addEventListener('pointerup', () => stop(true));
    pad.addEventListener('pointerleave', () => stop());
    pad.addEventListener('pointercancel', () => stop()); // the browser took over (page swipe)
    pad.addEventListener('contextmenu', e => e.preventDefault());
}
