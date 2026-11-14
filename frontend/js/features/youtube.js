// Paste a YouTube link, play it on the TV.
import { api } from '../core/api.js';
import { closeSheets } from '../ui/sheets.js';
import { $, haptic, toast } from '../ui/helpers.js';

export function initYoutube() {
    const form = $('youtubeForm');
    const field = $('youtubeUrl');
    form.addEventListener('submit', async e => {
        e.preventDefault();
        const url = field.value.trim();
        if (!url) {
            field.focus();
            return;
        }
        haptic();
        try {
            await api('/tv/youtube', { method: 'POST', body: { url } });
            toast('Playing on TV');
            field.value = '';
            field.blur();
            closeSheets();
        } catch (e) {
            toast(e.message);
        }
    });
}
