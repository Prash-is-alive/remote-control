// One persistent WebSocket to the backend: fast pointer/keyboard commands out,
// live TV status in. Reconnects automatically. Message format: see backend/api/live.py.
import { WS_URL } from './config.js';

const listeners = new Map();
let ws = null;
let retryTimer = null;

export function connectSocket() {
    clearTimeout(retryTimer);
    if (ws && ws.readyState <= WebSocket.OPEN) return;
    try {
        ws = new WebSocket(WS_URL);
    } catch {
        retryTimer = setTimeout(connectSocket, 1500);
        return;
    }
    const socket = ws;
    socket.onopen = () => emit('open');
    socket.onclose = () => {
        if (socket !== ws) return;
        emit('close');
        retryTimer = setTimeout(connectSocket, 1500);
    };
    socket.onmessage = event => {
        let msg;
        try {
            msg = JSON.parse(event.data);
        } catch {
            return;
        }
        emit(msg.type, msg);
    };
}

export const isOpen = () => ws?.readyState === WebSocket.OPEN;

/** Send a command. Returns false (and sends nothing) when the socket isn't open. */
export function send(message) {
    if (!isOpen()) return false;
    ws.send(message);
    return true;
}

export const bufferedAmount = () => ws?.bufferedAmount ?? 0;

/** Listen for 'open', 'close', or a server message type ('status', 'error', 'pong'). */
export function on(type, fn) {
    if (!listeners.has(type)) listeners.set(type, new Set());
    listeners.get(type).add(fn);
}

function emit(type, data) {
    listeners.get(type)?.forEach(fn => fn(data));
}

document.addEventListener('visibilitychange', () => {
    if (!document.hidden) connectSocket();
});
