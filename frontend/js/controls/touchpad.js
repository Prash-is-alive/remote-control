// Touchpad: one finger moves the pointer, tap clicks, two fingers scroll, two-finger tap = Back.
// Movement is accumulated and sent once per animation frame over the WebSocket.
import { api } from '../core/api.js';
import { settings } from '../core/settings.js';
import { bufferedAmount, isOpen, send } from '../core/socket.js';
import { TV_OFF_MESSAGE, tvIsOff } from '../state/status.js';
import { $, haptic, toast } from '../ui/helpers.js';
import { press } from './buttons.js';

// webOS hides its pointer after a few seconds without movement, and a tap would then click blind
// wherever it was left (an app tile, say). So the first tap after a pause only shows the pointer.
const POINTER_IDLE_MS = 5000;
const TAP_MAX_MS = 280;
const TAP_MAX_MOVE = 8;

const move = { dx: 0, dy: 0, sx: 0, sy: 0 };
let lastPointerMove = 0;
let frameQueued = false;
let httpBusy = false;

function queueFlush() {
    if (!frameQueued) {
        frameQueued = true;
        requestAnimationFrame(flush);
    }
}

function flush() {
    frameQueued = false;
    if (tvIsOff()) {
        move.dx = move.dy = move.sx = move.sy = 0;
        return;
    }
    const dx = Math.trunc(move.dx), dy = Math.trunc(move.dy);
    const sx = Math.trunc(move.sx), sy = Math.trunc(move.sy);
    if (!dx && !dy && !sx && !sy) return;

    if (isOpen()) {
        if (bufferedAmount() > 4096) { queueFlush(); return; } // network is behind: keep accumulating
        if (dx || dy) { send(`m ${dx} ${dy}`); move.dx -= dx; move.dy -= dy; lastPointerMove = Date.now(); }
        if (sx || sy) { send(`s ${sx} ${sy}`); move.sx -= sx; move.sy -= sy; }
    } else if (!httpBusy) {
        httpBusy = true; // HTTP fallback: one request in flight at a time
        move.dx -= dx; move.dy -= dy; move.sx -= sx; move.sy -= sy;
        const jobs = [];
        if (dx || dy) { jobs.push(api('/tv/pointer/move', { method: 'POST', body: { dx, dy } })); lastPointerMove = Date.now(); }
        if (sx || sy) jobs.push(api('/tv/pointer/scroll', { method: 'POST', body: { dx: sx, dy: sy } }));
        Promise.allSettled(jobs).finally(() => { httpBusy = false; queueFlush(); });
    }
}

function addScroll(fingerDx, fingerDy) {
    const k = 0.5 * settings.scrollSpeed * (settings.natural ? -1 : 1);
    move.sx += fingerDx * k;
    move.sy += fingerDy * k;
    queueFlush();
}

function click() {
    haptic();
    if (tvIsOff()) {
        toast(TV_OFF_MESSAGE);
        return;
    }
    if (Date.now() - lastPointerMove > POINTER_IDLE_MS) {
        if (!send('m 1 0') || !send('m -1 0')) api('/tv/pointer/move', { method: 'POST', body: { dx: 1, dy: 0 } }).catch(() => {});
        lastPointerMove = Date.now();
        toast('Pointer shown · tap again to click');
        return;
    }
    flush(); // land pending movement first; the socket keeps order
    if (!send('c')) api('/tv/pointer/click', { method: 'POST' }).catch(() => {});
}

function initSurface() {
    const surface = $('surface');
    const card = $('padCard');
    const pointers = new Map();
    let gesture = null;

    const placeDot = (p, x, y) => {
        const r = surface.getBoundingClientRect();
        p.dot.style.left = `${x - r.left}px`;
        p.dot.style.top = `${y - r.top}px`;
    };

    surface.addEventListener('pointerdown', e => {
        e.preventDefault();
        surface.setPointerCapture(e.pointerId);
        const p = { x: e.clientX, y: e.clientY, dot: document.createElement('div') };
        p.dot.className = 'touch-dot';
        surface.appendChild(p.dot);
        placeDot(p, e.clientX, e.clientY);
        pointers.set(e.pointerId, p);
        card.classList.add('used');
        if (pointers.size === 1) gesture = { t: Date.now(), x: e.clientX, y: e.clientY, moved: false, fingers: 1 };
        else if (gesture) gesture.fingers = Math.max(gesture.fingers, pointers.size);
    });

    surface.addEventListener('pointermove', e => {
        const p = pointers.get(e.pointerId);
        if (!p) return;
        const dx = e.clientX - p.x, dy = e.clientY - p.y;
        p.x = e.clientX;
        p.y = e.clientY;
        placeDot(p, e.clientX, e.clientY);
        if (gesture && !gesture.moved && Math.hypot(e.clientX - gesture.x, e.clientY - gesture.y) > TAP_MAX_MOVE) gesture.moved = true;

        if (pointers.size >= 2) {
            addScroll(dx / pointers.size, dy / pointers.size);
        } else {
            const accel = 1 + Math.min(Math.hypot(dx, dy) / 14, 2); // quick flicks travel further
            move.dx += dx * settings.speed * accel;
            move.dy += dy * settings.speed * accel;
            queueFlush();
        }
    });

    const end = e => {
        const p = pointers.get(e.pointerId);
        if (!p) return;
        p.dot.classList.add('lifting'); // fades out, then is removed
        setTimeout(() => p.dot.remove(), 220);
        pointers.delete(e.pointerId);
        if (pointers.size || !gesture) return;
        const tap = e.type === 'pointerup' && !gesture.moved && Date.now() - gesture.t < TAP_MAX_MS;
        if (tap) gesture.fingers >= 2 ? press('BACK') : click();
        gesture = null;
    };
    surface.addEventListener('pointerup', end);
    surface.addEventListener('pointercancel', end);
    surface.addEventListener('contextmenu', e => e.preventDefault());
}

function initScrollStrip() {
    const strip = $('scrollStrip');
    const thumb = $('scrollThumb');
    let lastY = null;
    let offset = 0;

    strip.addEventListener('pointerdown', e => {
        e.preventDefault();
        strip.setPointerCapture(e.pointerId);
        lastY = e.clientY;
        offset = 0;
        haptic();
    });
    strip.addEventListener('pointermove', e => {
        if (lastY === null) return;
        const dy = e.clientY - lastY;
        lastY = e.clientY;
        const limit = strip.clientHeight * 0.3;
        offset = Math.max(-limit, Math.min(limit, offset + dy));
        thumb.style.transform = `translateY(calc(-50% + ${offset}px))`;
        addScroll(0, dy * 1.5);
    });
    const release = () => {
        lastY = null;
        thumb.style.transition = 'transform .2s';
        thumb.style.transform = 'translateY(-50%)';
        setTimeout(() => { thumb.style.transition = ''; }, 200);
    };
    strip.addEventListener('pointerup', release);
    strip.addEventListener('pointercancel', release);
}

export function initTouchpad() {
    initSurface();
    initScrollStrip();
}
