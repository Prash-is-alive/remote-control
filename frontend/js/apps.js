// Installed apps grid with search, in the Apps sheet (bottom bar). The app on screen is outlined (kept live by status updates).
import { api } from './api.js';
import { closeSheets } from './sheets.js';
import { onStatus } from './status.js';
import { $, emptyMessage, haptic, iconImage, toast } from './ui.js';

let apps = [];
let foreground = null;
let loaded = false;

export async function loadApps() {
    const grid = $('appGrid');
    grid.replaceChildren(emptyMessage('Loading apps…'));
    try {
        const data = await api('/tv/apps');
        apps = data.apps;
        foreground = data.foreground;
        loaded = true;
        render();
    } catch (e) {
        grid.replaceChildren(emptyMessage(e.message));
    }
}

export function loadAppsOnce() {
    if (!loaded) loadApps();
}

function render() {
    const query = $('appFilter').value.trim().toLowerCase();
    const matches = apps.filter(a => a.title.toLowerCase().includes(query));
    const grid = $('appGrid');
    if (!matches.length) {
        grid.replaceChildren(emptyMessage('No apps match.'));
        return;
    }
    grid.replaceChildren(...matches.map(app => {
        const tile = document.createElement('button');
        tile.className = 'app-tile' + (app.id === foreground ? ' running' : '');
        tile.addEventListener('click', () => launch(app));
        const label = document.createElement('span');
        label.textContent = app.title;
        tile.append(iconImage(app.id, 'app-icon', app.title, app.bgColor), label);
        return tile;
    }));
}

async function launch(app) {
    haptic();
    try {
        await api('/tv/apps/launch', { method: 'POST', body: { id: app.id } });
        toast(`Opening ${app.title}`);
        closeSheets(); // the app is on the TV now; back to the remote
    } catch (e) {
        toast(e.message);
    }
}

export function initApps() {
    $('appFilter').addEventListener('input', render);
    // Opened from the bottom bar: load once, start each visit with an empty search.
    $('sheet-apps').addEventListener('sheet:open', () => {
        if ($('appFilter').value) {
            $('appFilter').value = '';
            if (loaded) render();
        }
        loadAppsOnce();
    });
    onStatus(s => {
        if (s.appId !== foreground) {
            foreground = s.appId;
            if (loaded) render();
        }
    });
}
