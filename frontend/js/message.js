// Show a short message in the corner of the TV screen. The panel and the phone keyboard stay up
// after sending, so several messages can go out in a row.
import { api } from './api.js';
import { $, haptic, toast } from './ui.js';

async function send() {
    const field = $('tvMessage');
    const message = field.value.trim();
    field.focus(); // keep the keyboard up (must happen during the tap on iOS)
    if (!message) return;
    haptic();
    field.value = ''; // clear now, during the tap; restored if sending fails
    try {
        await api('/tv/toast', { method: 'POST', body: { message } });
        toast('Shown on TV');
    } catch (err) {
        field.value = message;
        toast(err.message);
    }
}

export function initMessage() {
    // Not a real form submit: iOS closes the keyboard when a form is submitted.
    $('tvMessageForm').addEventListener('submit', e => {
        e.preventDefault();
        send();
    });
    $('tvMessage').addEventListener('keydown', e => {
        if (e.key === 'Enter') {
            e.preventDefault();
            send();
        }
    });
}
