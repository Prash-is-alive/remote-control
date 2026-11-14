// Menu search. Matches menu rows (title, subtitle, data-keywords) and any control inside a sheet
// marked [data-search="Label"] (plus optional data-keywords). Picking a control opens its sheet
// and highlights it. New features become searchable just by adding those attributes.
import { openSheet } from './sheets.js';
import { $, haptic } from './ui.js';

const normalize = text => text.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');

function controlsIndex() {
    return [...document.querySelectorAll('.sheet [data-search]')].map(el => {
        const sheet = el.closest('.sheet');
        return {
            el,
            label: el.dataset.search,
            sheet: sheet.id.replace('sheet-', ''),
            where: sheet.querySelector('.sheet-head h2')?.textContent || '',
            text: normalize(`${el.dataset.search} ${el.dataset.keywords || ''}`),
        };
    });
}

function highlight(el) {
    el.scrollIntoView({ block: 'center', behavior: 'smooth' });
    el.classList.remove('flash');
    void el.offsetWidth; // restart the animation
    el.classList.add('flash');
    setTimeout(() => el.classList.remove('flash'), 1800);
}

function resultRow(hit) {
    const row = document.createElement('button');
    row.className = 'menu-item';
    const text = document.createElement('span');
    text.className = 'menu-text';
    const title = document.createElement('span');
    title.className = 'menu-title';
    title.textContent = hit.label;
    const sub = document.createElement('span');
    sub.className = 'menu-sub';
    sub.textContent = `In ${hit.where}`;
    text.append(title, sub);
    row.append(text);
    row.insertAdjacentHTML('beforeend', '<svg class="i chevron"><use href="#i-chevron-right"/></svg>');
    row.addEventListener('click', () => {
        haptic();
        openSheet(hit.sheet);
        setTimeout(() => highlight(hit.el), 320); // after the sheet slides in
    });
    return row;
}

export function initMenu() {
    const input = $('menuSearch');
    const results = $('menuResults');
    const empty = $('menuEmpty');
    const groups = [...document.querySelectorAll('#sheet-menu .menu-group:not(#menuResults)')];
    const controls = controlsIndex();

    const search = () => {
        const words = normalize(input.value.trim()).split(/\s+/).filter(Boolean);
        const matches = text => words.every(word => text.includes(word));

        let rowsShown = 0;
        groups.forEach(group => {
            let visible = 0;
            group.querySelectorAll('.menu-item').forEach(row => {
                const show = !words.length || matches(normalize(`${row.textContent} ${row.dataset.keywords || ''}`));
                row.hidden = !show;
                if (show) visible++;
            });
            group.hidden = visible === 0;
            rowsShown += visible;
        });

        const hits = words.length ? controls.filter(c => matches(c.text)) : [];
        results.replaceChildren(...hits.map(resultRow));
        results.hidden = hits.length === 0;
        empty.hidden = !words.length || rowsShown > 0 || hits.length > 0;
    };

    input.addEventListener('input', search);
    input.addEventListener('keydown', e => {
        if (e.key === 'Enter') {
            e.preventDefault();
            // Enter opens the first match
            document.querySelector('#sheet-menu .menu-item:not([hidden])')?.click();
        }
    });
    // Start fresh each time the menu opens.
    $('sheet-menu').addEventListener('sheet:open', () => {
        input.value = '';
        search();
    });
}
