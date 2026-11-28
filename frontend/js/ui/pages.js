// Swipeable pages (native scroll-snap) with dot navigation. Remembers the last page.
// On tablets and laptops the CSS shows both pages side by side and this stays idle.
import { saveSetting, settings } from '../core/settings.js';
import { $ } from './helpers.js';

let current = -1;

const dots = () => document.querySelectorAll('#dots button');

export function goToPage(index, smooth = true) {
    const pages = $('pages');
    pages.scrollTo({ left: index * pages.clientWidth, behavior: smooth ? 'smooth' : 'auto' });
}

function update() {
    const pages = $('pages');
    if (!pages.clientWidth) return; // wide layouts show every page at once: nothing to track
    const index = Math.round(pages.scrollLeft / pages.clientWidth);
    if (index === current) return;
    current = index;
    dots().forEach((dot, n) => dot.classList.toggle('active', n === index));
    saveSetting('page', index);
}

export function initPages() {
    dots().forEach((dot, n) => dot.addEventListener('click', () => goToPage(n)));
    $('pages').addEventListener('scroll', update, { passive: true });
    window.addEventListener('resize', () => goToPage(Math.max(current, 0), false));
    goToPage(Math.min(settings.page || 0, dots().length - 1), false);
    update();
}
