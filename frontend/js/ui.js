import { iconUrl } from './api.js';
import { settings } from './settings.js';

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

/** Connection banner above the controls. Pass null to hide it. */
export function setBanner(text, isError = false) {
    const banner = $('banner');
    banner.hidden = !text;
    $('nowBar').hidden = !!text;
    if (text) {
        banner.textContent = text;
        banner.classList.toggle('error', isError);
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
