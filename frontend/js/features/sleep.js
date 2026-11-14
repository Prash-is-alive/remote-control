// Sleep timer sheet. The countdown itself runs in the backend.
import { api } from '../core/api.js';
import { closeSheets } from '../ui/sheets.js';
import { getSleepRemaining, onStatus } from '../state/status.js';
import { $, formatMinutes, haptic, toast } from '../ui/helpers.js';

async function setTimer(minutes) {
    haptic();
    try {
        await api('/tv/sleep', { method: 'POST', body: { minutes } });
        toast(minutes ? `TV turns off in ${formatMinutes(minutes * 60)}` : 'Sleep timer off');
        closeSheets();
    } catch (e) {
        toast(e.message);
    }
}

function render() {
    const remaining = getSleepRemaining();
    $('sleepCancel').hidden = remaining == null;
    $('sleepStatus').textContent = remaining == null
        ? 'The TV turns itself off when the timer ends.'
        : `The TV turns off in ${formatMinutes(remaining)}.`;
}

export function initSleep() {
    document.querySelectorAll('[data-sleep]').forEach(btn => {
        btn.addEventListener('click', () => setTimer(Number(btn.dataset.sleep)));
    });
    onStatus(render);
    render();
}
