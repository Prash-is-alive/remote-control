// Inputs sheet: HDMI / AV sources, with the current one highlighted.
import { api } from '../core/api.js';
import { closeSheets, openSheet } from '../ui/sheets.js';
import { $, emptyMessage, haptic, iconImage, toast } from '../ui/helpers.js';

export async function openInputs() {
    openSheet('inputs');
    const list = $('inputList');
    list.replaceChildren(emptyMessage('Loading…'));
    let data;
    try {
        data = await api('/tv/inputs');
    } catch (e) {
        list.replaceChildren(emptyMessage(e.message));
        return;
    }
    list.replaceChildren(...data.inputs.map(input => {
        const item = document.createElement('button');
        item.className = 'list-item' + (input.appId && input.appId === data.foreground ? ' current' : '');
        const label = document.createElement('div');
        label.className = 'grow';
        label.textContent = input.label;
        item.append(iconImage(input.id, 'ph', input.label), label);
        if (input.connected) {
            const badge = document.createElement('span');
            badge.className = 'badge';
            badge.textContent = 'Connected';
            item.append(badge);
        }
        item.addEventListener('click', () => switchTo(input));
        return item;
    }));
}

async function switchTo(input) {
    haptic();
    try {
        await api('/tv/inputs/switch', { method: 'POST', body: { id: input.id } });
        toast(`Switched to ${input.label}`);
        closeSheets();
    } catch (e) {
        toast(e.message);
    }
}
