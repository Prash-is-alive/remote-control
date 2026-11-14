// Buttons, power and screen.
import { api } from './api.js';
import { send } from './socket.js';
import { TV_OFF_MESSAGE, tvIsOff } from './status.js';
import { haptic, toast } from './ui.js';

/** Press a remote button. Uses the WebSocket when open, HTTP otherwise. */
export async function press(name) {
    haptic();
    if (tvIsOff()) {
        toast(TV_OFF_MESSAGE);
        return;
    }
    if (send(`b ${name}`)) return;
    try {
        await api('/tv/button', { method: 'POST', body: { name } });
    } catch (e) {
        toast(e.message);
    }
}

/** Fire once on press, then repeat while held (volume, channel, arrows). */
export function bindHold(el, fire) {
    let delay;
    let repeat;
    const stop = () => {
        clearTimeout(delay);
        clearInterval(repeat);
        el.classList.remove('held');
    };
    el.addEventListener('pointerdown', e => {
        e.preventDefault();
        el.classList.add('held');
        fire();
        delay = setTimeout(() => { repeat = setInterval(fire, 130); }, 420);
    });
    ['pointerup', 'pointerleave', 'pointercancel'].forEach(type => el.addEventListener(type, stop));
    el.addEventListener('contextmenu', e => e.preventDefault());
}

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
