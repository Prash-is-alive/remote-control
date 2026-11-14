// Entry point: wires every control to its module.
//   [data-press="NAME"]  press a remote button     [data-hold="NAME"]  press, repeat while held
//   [data-sheet="name"]  open a bottom sheet       [data-page="N"]     go to page N
//   [data-action="x"]    run actions[x]            [data-close-sheets] close sheets
import { initAbout } from './about.js';
import { initApps, loadApps, loadAppsOnce } from './apps.js';
import { initConnection, retry } from './connection.js';
import { initDpad } from './dpad.js';
import { openInputs } from './inputs.js';
import { initInstall, install } from './install.js';
import { initKeyboard, keyboardActions } from './keyboard.js';
import { initMenu } from './menu.js';
import { initMessage } from './message.js';
import { goToPage, initPages } from './pages.js';
import { bindHold, press, setScreen, togglePower } from './remote.js';
import { initSettingsSheet } from './settings.js';
import { closeSheets, initSheets, openSheet } from './sheets.js';
import { initSleep } from './sleep.js';
import { on } from './socket.js';
import { getStatus, initStatus } from './status.js';
import { initTouchpad } from './touchpad.js';
import { initVolume } from './volume.js';
import { toast } from './ui.js';
import { initYoutube } from './youtube.js';

const APPS_PAGE = 2;

const actions = {
    power: togglePower,
    inputs: openInputs,
    reconnect: retry,
    'screen-on': () => setScreen(true),
    'screen-toggle': () => { setScreen(getStatus().power === 'screenOff'); closeSheets(); },
    'reload-apps': loadApps,
    'toggle-extra-keys': () => document.getElementById('extraKeys').classList.toggle('open'),
    install,
    ...keyboardActions,
};

// iOS Safari only applies :active (our press feedback) while the page listens for touches.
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
initTouchpad();
initVolume();
initDpad();
initApps();
initKeyboard();
initYoutube();
initMessage();
initAbout();
initSleep();
initInstall();
initPages(index => { if (index === APPS_PAGE) loadAppsOnce(); });

on('error', msg => toast(msg.message));
initConnection();
