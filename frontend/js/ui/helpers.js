// Small DOM and feedback helpers shared by every module.
import { iconUrl } from '../core/api.js';
import { settings } from '../core/settings.js';

export const $ = id => document.getElementById(id);

export function haptic(ms = 8) {
    if (settings.haptics) navigator.vibrate?.(ms);
}

let toastTimer;
export function toast(message) {
    const el = $('toast');
    el.textContent = message;
    el.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('show'), 2400);
}

/**
 * Connection banner above the controls (owned by connection.js). Pass null to hide it.
 * @param {'loading'|'error'|'action'} kind  loading shows a spinner; error and action are tappable
 */
export function setBanner(text, kind = 'loading') {
    const banner = $('banner');
    banner.hidden = !text;
    $('nowBar').hidden = !!text;
    if (!text) return;
    banner.className = `banner ${kind}`;
    banner.disabled = kind === 'loading'; // error and action banners are tappable
    const label = document.createElement('span');
    label.textContent = text;
    if (kind === 'loading') {
        const spinner = document.createElement('span');
        spinner.className = 'spinner';
        spinner.setAttribute('aria-hidden', 'true');
        banner.replaceChildren(spinner, label);
    } else {
        banner.replaceChildren(label);
    }
}

/** An app/input icon fetched through the backend, falling back to the first letter of its name. */
export function iconImage(id, className, name, background) {
    const img = document.createElement('img');
    img.className = className;
    img.alt = '';
    img.loading = 'lazy';
    img.src = iconUrl(id);
    if (background) img.style.background = background;
    img.onerror = () => {
        const fallback = document.createElement('div');
        fallback.className = className;
        fallback.textContent = (name || '?').charAt(0).toUpperCase();
        img.replaceWith(fallback);
    };
    return img;
}

export function emptyMessage(text) {
    const el = document.createElement('div');
    el.className = 'empty';
    el.textContent = text;
    return el;
}

export function formatMinutes(seconds) {
    const minutes = Math.ceil(seconds / 60);
    if (minutes < 60) return `${minutes} min`;
    const rest = minutes % 60;
    return rest ? `${Math.floor(minutes / 60)} h ${rest} min` : `${minutes / 60} h`;
}
