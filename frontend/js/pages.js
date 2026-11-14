// Swipeable pages with dot navigation. Remembers the last page.
import { saveSetting, settings } from './settings.js';
import { $ } from './ui.js';

let current = -1;
let onEnter = () => {};

export function goToPage(index, smooth = true) {
    const pages = $('pages');
    pages.scrollTo({ left: index * pages.clientWidth, behavior: smooth ? 'smooth' : 'auto' });
}

function update() {
    const pages = $('pages');
    const index = Math.round(pages.scrollLeft / pages.clientWidth);
    if (index === current) return;
    current = index;
    document.querySelectorAll('#dots button').forEach((dot, n) => dot.classList.toggle('active', n === index));
    saveSetting('page', index);
    onEnter(index);
}

/** @param {(index: number) => void} enterHandler called whenever a page becomes visible */
export function initPages(enterHandler) {
    onEnter = enterHandler;
    document.querySelectorAll('#dots button').forEach((dot, n) => dot.addEventListener('click', () => goToPage(n)));
    $('pages').addEventListener('scroll', update, { passive: true });
    window.addEventListener('resize', () => goToPage(Math.max(current, 0), false));
    const pageCount = document.querySelectorAll('#dots button').length;
    goToPage(Math.min(settings.page || 0, pageCount - 1), false);
    update();
}
