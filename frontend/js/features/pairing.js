// TV pairing, at the bottom of Settings.
//   paired      -> Unpair (tap twice: the first tap turns it into "Confirm unpair" for 4 s)
//   not paired  -> the steps and a Pair button that shows the TV's "Allow" prompt and waits for it
import { api } from '../core/api.js';
import { openSheet } from '../ui/sheets.js';
import { onStatus } from '../state/status.js';
import { $, haptic, toast } from '../ui/helpers.js';

const CONFIRM_FOR = 4000;
let confirmTimer = null;
let pairing = false;

function render(paired) {
    $('pairedRow').hidden = !paired;
    $('unpairedRow').hidden = paired;
    if (paired) resetUnpair();
}

function resetUnpair() {
    clearTimeout(confirmTimer);
    const btn = $('unpairBtn');
    btn.textContent = 'Unpair';
    btn.classList.remove('confirming');
    btn.disabled = false;
}

async function unpair() {
    const btn = $('unpairBtn');
    if (!btn.classList.contains('confirming')) {
        // Unpairing can't be undone from the phone (it needs Allow on the TV), so confirm first.
        btn.textContent = 'Confirm unpair';
        btn.classList.add('confirming');
        haptic(10);
        confirmTimer = setTimeout(resetUnpair, CONFIRM_FOR);
        return;
    }
    clearTimeout(confirmTimer);
    btn.disabled = true;
    btn.textContent = 'Unpairing…';
    try {
        await api('/tv/unpair', { method: 'POST' });
        toast('Unpaired from the TV');
        render(false);
        $('pairStatus').textContent = 'Pair once so this remote can control the TV.';
    } catch (e) {
        toast(e.message);
        resetUnpair();
    }
}

async function pair() {
    if (pairing) return;
    pairing = true;
    const btn = $('pairBtn');
    const status = $('pairStatus');
    btn.disabled = true;
    btn.textContent = 'Waiting…';
    status.classList.remove('warn');
    status.textContent = 'Now choose Allow on the TV (you have 60 seconds).';
    haptic();
    try {
        await api('/tv/pair', { method: 'POST' });
        toast('Paired with the TV');
        render(true);
    } catch (e) {
        status.textContent = `${e.message}. Check the TV is on, then try again.`;
        status.classList.add('warn');
    } finally {
        pairing = false;
        btn.disabled = false;
        btn.textContent = 'Pair';
    }
}

/** Open Settings at the pairing steps (from the "Not paired" banner). */
export function showPairing() {
    openSheet('settings');
    requestAnimationFrame(() => $('pairSection').scrollIntoView({ block: 'start', behavior: 'smooth' }));
}

export function initPairing() {
    $('unpairBtn').addEventListener('click', unpair);
    $('pairBtn').addEventListener('click', pair);
    onStatus(s => {
        if (s.paired != null && !pairing) render(s.paired);
    });
}
