// Live typing: edits in the phone's text box are mirrored into the TV's focused text field by
// diffing against what the TV already has and sending only "delete N" and "insert text".
import { api } from '../core/api.js';
import { isOpen, send } from '../core/socket.js';
import { $, haptic, toast } from '../ui/helpers.js';

let onTv = [];                     // characters we believe are in the TV's field (code points)
let httpQueue = Promise.resolve(); // keeps HTTP fallback edits in order

function sendEdit({ remove = 0, insert = '', enter = false }) {
    if (isOpen()) { // the socket keeps commands in order
        if (remove) send(`d ${remove}`);
        if (insert) send(`t ${insert}`);
        if (enter) send('k');
        return;
    }
    httpQueue = httpQueue
        .then(() => api('/tv/keyboard', { method: 'POST', body: { delete: remove, insert, enter } }))
        .catch(e => toast(e.message));
}

function sync() {
    const next = [...$('liveText').value];
    let same = 0;
    while (same < onTv.length && same < next.length && onTv[same] === next[same]) same++;
    const remove = onTv.length - same;
    const insert = next.slice(same).join('');
    if (remove || insert) sendEdit({ remove, insert });
    onTv = next;
}

function pressEnter() {
    haptic();
    sendEdit({ enter: true });
    $('liveText').value = '';
    onTv = [];
    $('liveText').focus(); // keep the keyboard up
    $('typeHint').textContent = 'Sent. Keep typing for a new search.';
}

function clearText() {
    if (onTv.length) sendEdit({ remove: onTv.length });
    $('liveText').value = '';
    onTv = [];
    $('liveText').focus();
}

// Voice input (Web Speech API)
let recognition = null;
let listening = false;

function initVoice() {
    const SpeechRecognition = window.SpeechRecognition || window.webkitSpeechRecognition;
    if (!SpeechRecognition) return;
    recognition = new SpeechRecognition();
    recognition.lang = navigator.language || 'en-US';
    recognition.interimResults = false;
    recognition.onresult = e => {
        const text = Array.from(e.results).map(r => r[0].transcript).join('');
        $('liveText').value = text;
        sync();
        pressEnter();
        $('typeHint').textContent = `Heard: “${text}”`;
    };
    recognition.onerror = e => {
        $('typeHint').textContent = e.error === 'not-allowed'
            ? 'Microphone blocked: browsers only allow it on HTTPS pages.'
            : `Voice error: ${e.error}`;
    };
    recognition.onend = () => {
        listening = false;
        $('voiceBtn').classList.remove('listening');
    };
}

function toggleVoice() {
    if (!recognition) {
        $('typeHint').textContent = 'Voice input is not supported in this browser.';
        return;
    }
    if (listening) {
        recognition.stop();
        return;
    }
    try {
        recognition.start();
        listening = true;
        $('voiceBtn').classList.add('listening');
        $('typeHint').textContent = 'Listening…';
    } catch {
        $('typeHint').textContent = 'Could not start voice input.';
    }
}

export const keyboardActions = { enter: pressEnter, 'clear-text': clearText, voice: toggleVoice };

export function initKeyboard() {
    const input = $('liveText');
    input.addEventListener('input', sync);
    input.addEventListener('keydown', e => {
        if (e.key === 'Enter') {
            e.preventDefault();
            pressEnter();
        }
    });
    initVoice();
}
