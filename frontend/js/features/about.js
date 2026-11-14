// "About TV" sheet: renders whatever sections /api/tv/info returns ({title, items: [[label, value]]}).
import { api } from '../core/api.js';
import { $, emptyMessage } from '../ui/helpers.js';

async function load() {
    const body = $('aboutBody');
    body.replaceChildren(emptyMessage('Reading TV info…'));
    let data;
    try {
        data = await api('/tv/info');
    } catch (e) {
        body.replaceChildren(emptyMessage(e.message));
        return;
    }
    const blocks = data.sections.map(section => {
        const group = document.createElement('section');
        group.className = 'info-group';
        const title = document.createElement('h3');
        title.textContent = section.title;
        const list = document.createElement('dl');
        for (const [label, value] of section.items) {
            const dt = document.createElement('dt');
            dt.textContent = label;
            const dd = document.createElement('dd');
            dd.textContent = value;
            list.append(dt, dd);
        }
        group.append(title, list);
        return group;
    });
    if (data.errors?.length) {
        const note = document.createElement('p');
        note.className = 'hint';
        note.textContent = `Some details couldn't be read: ${data.errors.join('; ')}`;
        blocks.push(note);
    }
    body.replaceChildren(...blocks);
}

export function initAbout() {
    $('sheet-about').addEventListener('sheet:open', load);
}
