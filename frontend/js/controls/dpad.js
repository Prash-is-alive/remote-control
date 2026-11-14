// Round arrow pad: four sectors around a central OK key.
//
// Keys highlight on touch-down and send on lift, so a touch that turns into a swipe presses nothing
// (OK would otherwise open whatever is highlighted on the TV). Horizontal swipes belong to the page
// carousel (touch-action: pan-x), which cancels the press. Arrows repeat while held.
import { $ } from '../ui/helpers.js';
import { CANCEL_DISTANCE, holdRepeat, press } from './buttons.js';

const KEYS = { up: 'UP', down: 'DOWN', left: 'LEFT', right: 'RIGHT', ok: 'ENTER' };
const OK_RADIUS = 0.18; // of the pad's width

export function initDpad() {
    const pad = $('dpad');
    let active = null; // { id, zone, x, y, hold }

    const zoneAt = e => {
        const r = pad.getBoundingClientRect();
        const x = e.clientX - (r.left + r.width / 2);
        const y = e.clientY - (r.top + r.height / 2);
        if (Math.hypot(x, y) < r.width * OK_RADIUS) return 'ok';
        if (Math.abs(x) > Math.abs(y)) return x > 0 ? 'right' : 'left';
        return y > 0 ? 'down' : 'up';
    };

    const finish = commit => {
        if (!active) return;
        const { hold, zone } = active;
        active = null;
        const tap = !hold.fired && !hold.ended;
        hold.end();
        if (commit && tap) press(KEYS[zone]);
    };

    pad.addEventListener('pointerdown', e => {
        if (e.button > 0) return;
        finish(false);
        const zone = zoneAt(e);
        const repeatKey = zone === 'ok' ? null : () => press(KEYS[zone]);
        pad.dataset.pressed = zone;
        active = { id: e.pointerId, zone, x: e.clientX, y: e.clientY, hold: holdRepeat(repeatKey, () => delete pad.dataset.pressed) };
    });
    pad.addEventListener('pointermove', e => {
        if (active && e.pointerId === active.id
            && Math.hypot(e.clientX - active.x, e.clientY - active.y) > CANCEL_DISTANCE) finish(false);
    });
    pad.addEventListener('pointerup', () => finish(true));
    pad.addEventListener('pointerleave', () => finish(false));
    pad.addEventListener('pointercancel', () => finish(false));
    pad.addEventListener('contextmenu', e => e.preventDefault());
}
