// Power and screen on/off.
import { api } from '../core/api.js';
import { haptic, toast } from '../ui/helpers.js';

export async function togglePower() {
    haptic(15);
    try {
        const { power } = await api('/tv/power', { method: 'POST' });
        toast(power ? 'Wake signal sent' : 'Turning the TV off');
    } catch (e) {
        toast(e.message);
    }
}

export async function setScreen(on) {
    haptic();
    try {
        await api('/tv/screen', { method: 'POST', body: { on } });
        toast(on ? 'Screen on' : 'Screen off · sound keeps playing');
    } catch (e) {
        toast(e.message);
    }
}
