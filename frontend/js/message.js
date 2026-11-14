// Show a short message in the corner of the TV screen.
import { api } from './api.js';
import { $, haptic, toast } from './ui.js';

export function initMessage() {
    const field = $('tvMessage');
    $('tvMessageForm').addEventListener('submit', async e => {
        e.preventDefault();
        const message = field.value.trim();
        if (!message) {
            field.focus();
            return;
        }
        haptic();
        try {
            await api('/tv/toast', { method: 'POST', body: { message } });
            toast('Shown on TV');
            field.value = '';
        } catch (err) {
            toast(err.message);
        }
    });
}
