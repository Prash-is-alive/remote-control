// Round arrow pad: the whole circle is split into four sectors around a central OK key.
import { press } from './remote.js';
import { $ } from './ui.js';

const KEYS = { up: 'UP', down: 'DOWN', left: 'LEFT', right: 'RIGHT', ok: 'ENTER' };

export function initDpad() {
    const pad = $('dpad');
    let delay;
    let repeat;

    const zoneAt = e => {
        const r = pad.getBoundingClientRect();
        const x = e.clientX - (r.left + r.width / 2);
        const y = e.clientY - (r.top + r.height / 2);
        if (Math.hypot(x, y) < r.width * 0.18) return 'ok';
        return Math.abs(x) > Math.abs(y) ? (x > 0 ? 'right' : 'left') : (y > 0 ? 'down' : 'up');
    };
    const stop = () => {
        clearTimeout(delay);
        clearInterval(repeat);
        delete pad.dataset.pressed;
    };

    pad.addEventListener('pointerdown', e => {
        e.preventDefault();
        const zone = zoneAt(e);
        pad.dataset.pressed = zone;
        press(KEYS[zone]);
        if (zone !== 'ok') delay = setTimeout(() => { repeat = setInterval(() => press(KEYS[zone]), 140); }, 450);
    });
    ['pointerup', 'pointerleave', 'pointercancel'].forEach(type => pad.addEventListener(type, stop));
    pad.addEventListener('contextmenu', e => e.preventDefault());
}
