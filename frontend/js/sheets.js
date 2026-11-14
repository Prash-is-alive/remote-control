// Bottom sheets: open with [data-sheet="name"], close by tapping outside, Escape, or dragging the handle down.
// The Menu sheet lists every extra feature; each opens its own sheet with a back button to the menu.
// A field marked [data-autofocus] gets focus when its sheet opens (this runs inside the tap,
// which is what lets iOS show the keyboard).
import { $ } from './ui.js';

export function openSheet(name) {
    closeSheets();
    const sheet = $(`sheet-${name}`);
    sheet.classList.add('open');
    sheet.scrollTop = 0;
    $('scrim').classList.add('open');
    sheet.dispatchEvent(new Event('sheet:open'));
    sheet.querySelector('[data-autofocus]')?.focus({ preventScroll: true });
}

export function closeSheets() {
    if (document.activeElement?.closest?.('.sheet')) document.activeElement.blur(); // dismiss the keyboard
    document.querySelectorAll('.sheet.open').forEach(sheet => sheet.classList.remove('open'));
    $('scrim').classList.remove('open');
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

export function initSheets() {
    trackKeyboard();
    // Buttons marked [data-keep-focus] (send, enter, clear next to a text box) must not take focus
    // away from the box: on iOS that closes the keyboard, and it can't be reopened after an await.
    document.addEventListener('pointerdown', e => {
        if (e.target.closest('[data-keep-focus]') && document.activeElement?.matches('input, textarea')) {
            e.preventDefault();
        }
    });
    document.querySelectorAll('.sheet .handle').forEach(handle => {
        const sheet = handle.parentElement;
        let startY = null;
        handle.addEventListener('pointerdown', e => {
            startY = e.clientY;
            handle.setPointerCapture(e.pointerId);
        });
        handle.addEventListener('pointermove', e => {
            if (startY === null) return;
            sheet.style.transition = 'none';
            sheet.style.transform = `translateY(${Math.max(0, e.clientY - startY)}px)`;
        });
        handle.addEventListener('pointerup', e => {
            sheet.style.transition = '';
            sheet.style.transform = '';
            if (startY !== null && e.clientY - startY > 70) closeSheets();
            startY = null;
        });
    });
    document.addEventListener('keydown', e => {
        if (e.key === 'Escape') closeSheets();
    });
}
