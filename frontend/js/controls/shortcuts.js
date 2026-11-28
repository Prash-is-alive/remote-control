// Keyboard shortcuts for laptops and tablets with a keyboard: arrows, Enter = OK, Backspace = Back,
// H = Home, M = Mute, + / − = volume, digits. Ignored while typing in a field or when a sheet is open
// (sheets have their own keys), and with ⌘ / Ctrl / Alt so browser shortcuts keep working.
// The arrow pad lights up the matching key, the same feedback a tap gives.
import { $ } from '../ui/helpers.js';
import { press } from './buttons.js';

const KEYS = {
    ArrowUp: 'UP', ArrowDown: 'DOWN', ArrowLeft: 'LEFT', ArrowRight: 'RIGHT', Enter: 'ENTER',
    Backspace: 'BACK', h: 'HOME', m: 'MUTE',
    '+': 'VOLUMEUP', '=': 'VOLUMEUP', '-': 'VOLUMEDOWN', '_': 'VOLUMEDOWN',
};
for (let n = 0; n <= 9; n++) KEYS[String(n)] = String(n);

const DPAD_ZONE = { UP: 'up', DOWN: 'down', LEFT: 'left', RIGHT: 'right', ENTER: 'ok' };
const REPEATS = new Set(['UP', 'DOWN', 'LEFT', 'RIGHT', 'VOLUMEUP', 'VOLUMEDOWN']);
const REPEAT_INTERVAL = 130; // ms, the same pace as holding an on-screen button

export function initShortcuts() {
    const dpad = $('dpad');
    let lastRepeat = 0;

    document.addEventListener('keydown', e => {
        if (e.metaKey || e.ctrlKey || e.altKey || e.defaultPrevented) return;
        if (document.querySelector('.sheet.open')) return;
        const target = e.target;
        if (target.closest?.('input, textarea, select, [contenteditable="true"]')) return;
        const name = KEYS[e.key.length === 1 ? e.key.toLowerCase() : e.key];
        if (!name) return;
        if (name === 'ENTER' && target.closest?.('button')) return; // Enter activates the focused button

        e.preventDefault();
        if (e.repeat) {
            if (!REPEATS.has(name) || e.timeStamp - lastRepeat < REPEAT_INTERVAL) return;
            lastRepeat = e.timeStamp;
        }
        if (DPAD_ZONE[name]) dpad.dataset.pressed = DPAD_ZONE[name];
        press(name);
    });

    const release = () => delete dpad.dataset.pressed;
    document.addEventListener('keyup', release);
    window.addEventListener('blur', release);
}
