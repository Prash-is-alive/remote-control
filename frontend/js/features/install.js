// "Add to Home Screen". Chrome only offers a one-tap install prompt on HTTPS pages;
// otherwise the Settings sheet shows the manual steps for each platform.
import { $ } from '../ui/helpers.js';

let deferredPrompt = null;

export function initInstall() {
    const standalone = matchMedia('(display-mode: standalone)').matches || navigator.standalone;
    if (standalone) {
        $('installHint').textContent = 'Installed. You are using the home screen app.';
        return;
    }
    window.addEventListener('beforeinstallprompt', e => {
        e.preventDefault();
        deferredPrompt = e;
        $('installBtn').hidden = false;
    });
}

export async function install() {
    if (!deferredPrompt) return;
    deferredPrompt.prompt();
    await deferredPrompt.userChoice;
    deferredPrompt = null;
    $('installBtn').hidden = true;
}
