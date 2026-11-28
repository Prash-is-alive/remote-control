// Entry point: initialises every module and wires declarative controls in index.html.
//   [data-press="NAME"]  press a remote button    [data-hold="NAME"]  press, repeat while held
//   [data-sheet="name"]  open a bottom sheet      [data-page="N"]     go to page N
//   [data-action="x"]    run actions[x]           [data-close-sheets] close sheets
import { initSettingsSheet } from './core/settings.js';
import { on } from './core/socket.js';
import { initConnection, retry } from './state/connection.js';
import { getStatus, initStatus } from './state/status.js';
import { toast } from './ui/helpers.js';
import { goToPage, initPages } from './ui/pages.js';
import { closeSheets, initSheets, openSheet } from './ui/sheets.js';
import { bindHold, press } from './controls/buttons.js';
import { initDpad } from './controls/dpad.js';
import { initShortcuts } from './controls/shortcuts.js';
import { initTouchpad } from './controls/touchpad.js';
import { initVolume } from './controls/volume.js';
import { initAbout } from './features/about.js';
import { initApps, loadApps } from './features/apps.js';
import { openInputs } from './features/inputs.js';
import { initInstall, install } from './features/install.js';
import { initKeyboard, keyboardActions } from './features/keyboard.js';
import { initMenu } from './features/menu.js';
import { initMessage } from './features/message.js';
import { initPairing, showPairing } from './features/pairing.js';
import { setScreen, togglePower } from './features/power.js';
import { initSleep } from './features/sleep.js';
import { initYoutube } from './features/youtube.js';

const actions = {
    power: togglePower,
    inputs: openInputs,
    reconnect: retry,
    'screen-on': () => setScreen(true),
    'screen-toggle': () => {
        setScreen(getStatus().power === 'screenOff');
        closeSheets();
    },
    'reload-apps': loadApps,
    'toggle-extra-keys': () => document.getElementById('extraKeys').classList.toggle('open'),
    install,
    ...keyboardActions,
};

// iOS Safari only applies :active styles while the page has a touch listener.
document.addEventListener('touchstart', () => {}, { passive: true });

document.addEventListener('click', e => {
    const el = e.target.closest('[data-press], [data-sheet], [data-page], [data-action], [data-close-sheets]');
    if (!el) return;
    if (el.dataset.press) press(el.dataset.press);
    else if (el.dataset.sheet) openSheet(el.dataset.sheet);
    else if (el.dataset.page) goToPage(Number(el.dataset.page));
    else if (el.dataset.action) actions[el.dataset.action]?.();
    else if ('closeSheets' in el.dataset) closeSheets();
});

document.querySelectorAll('[data-hold]').forEach(el => bindHold(el, () => press(el.dataset.hold)));

initSettingsSheet();
initSheets();
initMenu();
initStatus();
initPages();
initTouchpad();
initVolume();
initDpad();
initShortcuts();
initApps();
initKeyboard();
initYoutube();
initMessage();
initAbout();
initPairing();
initSleep();
initInstall();

on('error', msg => toast(msg.message));
initConnection({ onNeedPairing: showPairing });
