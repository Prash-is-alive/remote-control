// Bottom sheets: open with [data-sheet="name"], close by tapping outside, Escape, or dragging the handle down.
import { $ } from './ui.js';

export function openSheet(name) {
    closeSheets();
    $(`sheet-${name}`).classList.add('open');
    $('scrim').classList.add('open');
}

export function closeSheets() {
    document.querySelectorAll('.sheet.open').forEach(sheet => sheet.classList.remove('open'));
    $('scrim').classList.remove('open');
}

export function initSheets() {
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
