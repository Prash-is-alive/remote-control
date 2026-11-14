// Bottom sheets. Open with [data-sheet="name"]; close by tapping outside, Escape, or dragging down.
//   open / close     CSS transform transition with the iOS drawer curve (interruptible)
//   sheet -> sheet   swaps in place: forward slides in from the right, back to the Menu from the left
//   drag to dismiss  the handle and title row track the finger 1:1, the scrim fades with it,
//                    pulling up rubber-bands, and release dismisses on distance or a flick
// A field marked [data-autofocus] is focused when its sheet opens; this runs inside the tap,
// which is what lets iOS show the keyboard.
import { $ } from './helpers.js';

const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
const EASE_OUT = 'cubic-bezier(0.23, 1, 0.32, 1)';

export function openSheet(name) {
    const next = $(`sheet-${name}`);
    const current = document.querySelector('.sheet.open');
    if (current === next) return;
    blurInsideSheet();

    if (current) {
        const fromX = name === 'menu' ? -24 : 24;
        current.classList.add('no-anim');
        next.classList.add('no-anim');
        current.classList.remove('open');
        next.classList.add('open');
        next.animate(
            reducedMotion.matches
                ? [{ opacity: 0 }, { opacity: 1 }]
                : [{ opacity: 0, transform: `translateX(${fromX}px)` }, { opacity: 1, transform: 'translateX(0)' }],
            { duration: 220, easing: EASE_OUT },
        );
        requestAnimationFrame(() => requestAnimationFrame(() => {
            current.classList.remove('no-anim');
            next.classList.remove('no-anim');
        }));
    } else {
        next.classList.add('open');
        $('scrim').classList.add('open');
    }
    next.scrollTop = 0;
    next.dispatchEvent(new Event('sheet:open'));
    next.querySelector('[data-autofocus]')?.focus({ preventScroll: true });
}

export function closeSheets() {
    blurInsideSheet();
    document.querySelectorAll('.sheet.open').forEach(sheet => sheet.classList.remove('open'));
    $('scrim').classList.remove('open');
}

function blurInsideSheet() {
    if (document.activeElement?.closest?.('.sheet')) document.activeElement.blur(); // dismiss the keyboard
}

/**
 * Keep sheets above the on-screen keyboard. On iOS the keyboard covers the page without
 * resizing it, so bottom-anchored sheets would sit underneath. The visual viewport tells us
 * how much of the screen is actually visible; the gap below it is the keyboard.
 * Exposes --kb (keyboard height) and --vvh (visible height) for the CSS.
 */
function trackKeyboard() {
    const vv = window.visualViewport;
    if (!vv) return;
    const root = document.documentElement.style;
    const update = () => {
        const keyboard = Math.max(0, Math.round(window.innerHeight - vv.height - vv.offsetTop));
        root.setProperty('--kb', `${keyboard}px`);
        root.setProperty('--vvh', `${Math.round(vv.height)}px`);
        document.body.classList.toggle('keyboard-open', keyboard > 80);
    };
    vv.addEventListener('resize', update);
    vv.addEventListener('scroll', update);
    update();
}

/** Rubber-band resistance: the further past the boundary, the less the sheet follows. */
function rubberband(overshoot, dimension, constant = 0.55) {
    return (overshoot * dimension * constant) / (dimension + constant * overshoot);
}

const DISMISS_DISTANCE = 0.35; // of the sheet's height
const DISMISS_VELOCITY = 0.5;  // px per ms, downward: a flick dismisses even over a short distance

function enableDragToDismiss(sheet) {
    const scrim = $('scrim');
    let drag = null;

    const start = e => {
        if (e.button > 0 || e.target.closest('button, input, a')) return;
        drag = {
            id: e.pointerId,
            startY: e.clientY,
            height: sheet.offsetHeight,
            samples: [{ y: e.clientY, t: e.timeStamp }],
            moved: false,
        };
        e.currentTarget.setPointerCapture(e.pointerId);
    };

    const move = e => {
        if (!drag || e.pointerId !== drag.id) return;
        const dy = e.clientY - drag.startY;
        if (!drag.moved) {
            if (Math.abs(dy) < 4) return; // a tap is not a drag
            drag.moved = true;
            sheet.classList.add('no-anim'); // no easing while the finger is down
            scrim.style.transition = 'none';
        }
        const y = dy >= 0 ? dy : -rubberband(-dy, drag.height);
        sheet.style.transform = `translateY(${y}px)`;
        scrim.style.opacity = String(1 - Math.max(0, y) / drag.height);
        drag.samples.push({ y: e.clientY, t: e.timeStamp });
        if (drag.samples.length > 5) drag.samples.shift();
    };

    const end = e => {
        if (!drag || e.pointerId !== drag.id) return;
        const { moved, startY, height, samples } = drag;
        drag = null;
        if (!moved) return;
        const first = samples[0];
        const last = samples[samples.length - 1];
        const velocity = last.t > first.t ? (last.y - first.y) / (last.t - first.t) : 0;
        const dy = e.clientY - startY;

        // Hand back to the CSS transition, which animates from where the finger let go.
        sheet.classList.remove('no-anim');
        scrim.style.transition = '';
        sheet.style.transform = '';
        scrim.style.opacity = '';
        if (e.type === 'pointerup' && (dy > height * DISMISS_DISTANCE || velocity > DISMISS_VELOCITY)) closeSheets();
    };

    sheet.querySelectorAll('.handle, .sheet-head').forEach(zone => {
        zone.addEventListener('pointerdown', start);
        zone.addEventListener('pointermove', move);
        zone.addEventListener('pointerup', end);
        zone.addEventListener('pointercancel', end);
    });
}

export function initSheets() {
    trackKeyboard();
    // Buttons marked [data-keep-focus] must not take focus from the text box beside them:
    // on iOS that closes the keyboard, and it can't be reopened after an await.
    document.addEventListener('pointerdown', e => {
        if (e.target.closest('[data-keep-focus]') && document.activeElement?.matches('input, textarea')) {
            e.preventDefault();
        }
    });
    document.querySelectorAll('.sheet').forEach(enableDragToDismiss);
    document.addEventListener('keydown', e => {
        if (e.key === 'Escape') closeSheets();
    });
}
