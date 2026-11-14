const HOST = location.hostname || 'localhost';
const API = `http://${HOST}:8000/api`;
let lastError = null;

// ---------------- Settings ----------------
const settings = { speed: 1.5, scrollSpeed: 1, natural: true, haptics: true, page: 0 };
try { Object.assign(settings, JSON.parse(localStorage.getItem('remoteSettings') || '{}')); } catch (e) {}
function saveSetting(key, value) {
    settings[key] = value;
    try { localStorage.setItem('remoteSettings', JSON.stringify(settings)); } catch (e) {}
}

// ---------------- Helpers ----------------
async function api(endpoint, method = 'GET', data = null) {
    try {
        const opts = { method, headers: { 'Content-Type': 'application/json' } };
        if (data && method !== 'GET') opts.body = JSON.stringify(data);
        const res = await fetch(API + endpoint, opts);
        const body = await res.json();
        if (!res.ok) throw new Error(body.message || `Error ${res.status}`);
        return body;
    } catch (err) {
        lastError = err.message === 'Failed to fetch' ? 'Backend not reachable on port 8000' : err.message;
        console.error('API', endpoint, lastError);
        return null;
    }
}

function haptic(ms = 8) { if (settings.haptics) navigator.vibrate?.(ms); }

let toastTimer;
function toast(msg) {
    const t = document.getElementById('toast');
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), 2200);
}

function setStatus(text, isError = false) {
    const s = document.getElementById('status');
    if (!text) { s.hidden = true; return; }
    s.hidden = false;
    s.textContent = text;
    s.classList.toggle('error', isError);
}

function setConnected(on, sub) {
    document.getElementById('connDot').classList.toggle('on', on);
    document.getElementById('connText').textContent = on ? 'Connected' : 'Not connected';
    document.getElementById('connSub').textContent = sub || 'TV 192.168.1.106';
}

// ---------------- Low-latency socket ----------------
let ws = null, wsReady = false, wsRetry = null;
function openSocket() {
    clearTimeout(wsRetry);
    try { ws = new WebSocket(`ws://${HOST}:8000/api/tv/ws`); } catch (e) { return; }
    ws.onopen = () => { wsReady = true; };
    ws.onclose = () => { wsReady = false; wsRetry = setTimeout(openSocket, 1500); };
    ws.onerror = () => {};
    ws.onmessage = e => {
        if (typeof e.data === 'string' && e.data.startsWith('e ')) setStatus('⚠️ ' + e.data.slice(2) + ' · tap to reconnect', true);
    };
}
function wsSend(msg) {
    if (wsReady && ws.readyState === WebSocket.OPEN) { ws.send(msg); return true; }
    return false;
}

// ---------------- TV connection ----------------
async function connectTV() {
    setStatus('Connecting to TV… (press "Allow" on the TV if it asks)');
    const r = await api('/tv/connect');
    if (r && r.status === 'connected') {
        setStatus(null);
        setConnected(true);
        if (!ws || ws.readyState > 1) openSocket();
    } else {
        setStatus('❌ ' + (lastError || 'Could not connect') + ' · tap to retry', true);
        setConnected(false, lastError);
    }
}

async function press(name) {
    haptic();
    if (!wsSend('b ' + name)) {
        const r = await api('/tv/button', 'POST', { name });
        if (!r) toast(lastError || 'Command failed');
    }
}

async function togglePower() {
    haptic(15);
    const r = await api('/tv/power', 'POST');
    if (!r) return toast(lastError || 'Power command failed');
    toast(r.power ? 'Wake signal sent' : 'Turning TV off');
    if (r.power) setTimeout(connectTV, 8000);
}

// Press-and-hold repeat for volume / channel rockers
function bindHold(el, fire) {
    let delay, repeat;
    const stop = () => { clearTimeout(delay); clearInterval(repeat); el.classList.remove('held'); };
    el.addEventListener('pointerdown', e => {
        e.preventDefault();
        el.classList.add('held');
        fire();
        delay = setTimeout(() => { repeat = setInterval(fire, 130); }, 420);
    });
    ['pointerup', 'pointerleave', 'pointercancel'].forEach(ev => el.addEventListener(ev, stop));
    el.addEventListener('contextmenu', e => e.preventDefault());
}

// ---------------- Pages ----------------
const pagesEl = document.getElementById('pages');
const dotEls = [...document.querySelectorAll('#dots button')];
let currentPage = -1;

function goToPage(i, smooth = true) {
    pagesEl.scrollTo({ left: i * pagesEl.clientWidth, behavior: smooth ? 'smooth' : 'auto' });
}
function onPageChange() {
    const i = Math.round(pagesEl.scrollLeft / pagesEl.clientWidth);
    if (i === currentPage) return;
    currentPage = i;
    dotEls.forEach((d, n) => d.classList.toggle('active', n === i));
    saveSetting('page', i);
    if (i === 2 && !appsLoaded) loadApps();
}
dotEls.forEach((d, n) => d.addEventListener('click', () => goToPage(n)));
pagesEl.addEventListener('scroll', onPageChange, { passive: true });

// ---------------- Touchpad ----------------
const move = { dx: 0, dy: 0, sx: 0, sy: 0 };
let frameQueued = false, httpBusy = false;

function queueFlush() {
    if (!frameQueued) { frameQueued = true; requestAnimationFrame(flushPointer); }
}

// Sends accumulated movement once per animation frame over the WebSocket.
function flushPointer() {
    frameQueued = false;
    const dx = Math.trunc(move.dx), dy = Math.trunc(move.dy);
    const sx = Math.trunc(move.sx), sy = Math.trunc(move.sy);
    if (!dx && !dy && !sx && !sy) return;

    if (wsReady && ws.readyState === WebSocket.OPEN) {
        if (ws.bufferedAmount > 4096) { queueFlush(); return; } // network is behind; keep accumulating
        if (dx || dy) { ws.send(`m ${dx} ${dy}`); move.dx -= dx; move.dy -= dy; }
        if (sx || sy) { ws.send(`s ${sx} ${sy}`); move.sx -= sx; move.sy -= sy; }
    } else if (!httpBusy) {
        // Fallback: HTTP, one request in flight at a time
        httpBusy = true;
        move.dx -= dx; move.dy -= dy; move.sx -= sx; move.sy -= sy;
        const jobs = [];
        if (dx || dy) jobs.push(api('/tv/mouse/move', 'POST', { dx, dy }));
        if (sx || sy) jobs.push(api('/tv/mouse/scroll', 'POST', { dx: sx, dy: sy }));
        Promise.all(jobs).finally(() => { httpBusy = false; queueFlush(); });
    }
}

function addScroll(fingerDx, fingerDy) {
    const k = 0.5 * settings.scrollSpeed * (settings.natural ? -1 : 1);
    move.sx += fingerDx * k;
    move.sy += fingerDy * k;
    queueFlush();
}

function click() {
    haptic();
    flushPointer(); // land pending movement first; the socket keeps order
    if (!wsSend('c')) api('/tv/mouse/click', 'POST');
}

(function initTouchpad() {
    const surface = document.getElementById('surface');
    const card = document.getElementById('padCard');
    const pointers = new Map();
    let gesture = null;

    const dotAt = (p, x, y) => {
        const r = surface.getBoundingClientRect();
        p.dot.style.left = (x - r.left) + 'px';
        p.dot.style.top = (y - r.top) + 'px';
    };

    surface.addEventListener('pointerdown', e => {
        e.preventDefault();
        surface.setPointerCapture(e.pointerId);
        const p = { x: e.clientX, y: e.clientY, dot: document.createElement('div') };
        p.dot.className = 'touch-dot';
        surface.appendChild(p.dot);
        dotAt(p, e.clientX, e.clientY);
        pointers.set(e.pointerId, p);
        card.classList.add('used');
        if (pointers.size === 1) gesture = { t: Date.now(), x: e.clientX, y: e.clientY, moved: false, fingers: 1 };
        else if (gesture) gesture.fingers = Math.max(gesture.fingers, pointers.size);
    });

    surface.addEventListener('pointermove', e => {
        const p = pointers.get(e.pointerId);
        if (!p) return;
        const dx = e.clientX - p.x, dy = e.clientY - p.y;
        p.x = e.clientX; p.y = e.clientY;
        dotAt(p, e.clientX, e.clientY);
        if (gesture && !gesture.moved && Math.hypot(e.clientX - gesture.x, e.clientY - gesture.y) > 8) gesture.moved = true;

        if (pointers.size >= 2) {
            addScroll(dx / pointers.size, dy / pointers.size);
        } else {
            const accel = 1 + Math.min(Math.hypot(dx, dy) / 14, 2); // quick flicks travel further
            move.dx += dx * settings.speed * accel;
            move.dy += dy * settings.speed * accel;
            queueFlush();
        }
    });

    const end = e => {
        const p = pointers.get(e.pointerId);
        if (!p) return;
        p.dot.remove();
        pointers.delete(e.pointerId);
        if (pointers.size || !gesture) return;
        const tap = e.type === 'pointerup' && !gesture.moved && Date.now() - gesture.t < 280;
        if (tap) gesture.fingers >= 2 ? press('BACK') : click();
        gesture = null;
    };
    surface.addEventListener('pointerup', end);
    surface.addEventListener('pointercancel', end);
    surface.addEventListener('contextmenu', e => e.preventDefault());

    // Scroll strip on the right edge
    const strip = document.getElementById('scrollStrip');
    const thumb = document.getElementById('scrollThumb');
    let stripY = null, offset = 0;
    strip.addEventListener('pointerdown', e => { e.preventDefault(); strip.setPointerCapture(e.pointerId); stripY = e.clientY; offset = 0; haptic(); });
    strip.addEventListener('pointermove', e => {
        if (stripY === null) return;
        const dy = e.clientY - stripY;
        stripY = e.clientY;
        offset = Math.max(-strip.clientHeight * 0.3, Math.min(strip.clientHeight * 0.3, offset + dy));
        thumb.style.transform = `translateY(calc(-50% + ${offset}px))`;
        addScroll(0, dy * 1.5);
    });
    const stripEnd = () => { stripY = null; thumb.style.transition = 'transform .2s'; thumb.style.transform = 'translateY(-50%)'; setTimeout(() => thumb.style.transition = '', 200); };
    strip.addEventListener('pointerup', stripEnd);
    strip.addEventListener('pointercancel', stripEnd);
})();

// ---------------- D-pad ----------------
(function initDpad() {
    const pad = document.getElementById('dpad');
    const keys = { up: 'UP', down: 'DOWN', left: 'LEFT', right: 'RIGHT', ok: 'ENTER' };
    let delay, repeat;

    const zone = e => {
        const r = pad.getBoundingClientRect();
        const x = e.clientX - (r.left + r.width / 2), y = e.clientY - (r.top + r.height / 2);
        if (Math.hypot(x, y) < r.width * 0.18) return 'ok';
        return Math.abs(x) > Math.abs(y) ? (x > 0 ? 'right' : 'left') : (y > 0 ? 'down' : 'up');
    };
    const stop = () => { clearTimeout(delay); clearInterval(repeat); delete pad.dataset.pressed; };

    pad.addEventListener('pointerdown', e => {
        e.preventDefault();
        const z = zone(e);
        pad.dataset.pressed = z;
        press(keys[z]);
        if (z !== 'ok') delay = setTimeout(() => { repeat = setInterval(() => press(keys[z]), 140); }, 450);
    });
    ['pointerup', 'pointerleave', 'pointercancel'].forEach(ev => pad.addEventListener(ev, stop));
    pad.addEventListener('contextmenu', e => e.preventDefault());
})();

// ---------------- Apps ----------------
let appsLoaded = false, apps = [], foreground = null;

async function loadApps() {
    const grid = document.getElementById('appGrid');
    grid.innerHTML = '<div class="empty">Loading apps…</div>';
    const r = await api('/tv/apps');
    if (!r) { grid.innerHTML = ''; const d = document.createElement('div'); d.className = 'empty'; d.textContent = '❌ ' + lastError; grid.append(d); return; }
    apps = r.apps; foreground = r.foreground; appsLoaded = true;
    renderApps();
}

function iconImg(id, cls, fallbackText, bg) {
    const img = document.createElement('img');
    img.className = cls; img.alt = ''; img.loading = 'lazy';
    img.src = `${API}/tv/icon/${encodeURIComponent(id)}`;
    if (bg) img.style.background = bg;
    img.onerror = () => {
        const d = document.createElement('div');
        d.className = cls; d.textContent = (fallbackText || '?').charAt(0).toUpperCase();
        img.replaceWith(d);
    };
    return img;
}

function renderApps() {
    const grid = document.getElementById('appGrid');
    const q = document.getElementById('appFilter').value.trim().toLowerCase();
    const list = apps.filter(a => a.title.toLowerCase().includes(q));
    grid.innerHTML = '';
    if (!list.length) { const d = document.createElement('div'); d.className = 'empty'; d.style.gridColumn = '1 / -1'; d.textContent = 'No apps match.'; grid.append(d); return; }
    for (const a of list) {
        const tile = document.createElement('button');
        tile.className = 'app-tile' + (a.id === foreground ? ' running' : '');
        tile.onclick = () => launchApp(a);
        const label = document.createElement('span');
        label.textContent = a.title;
        tile.append(iconImg(a.id, 'app-icon', a.title, a.bgColor), label);
        grid.append(tile);
    }
}

async function launchApp(a) {
    haptic();
    const r = await api('/tv/app/launch', 'POST', { id: a.id });
    if (r) { foreground = a.id; renderApps(); toast('Opening ' + a.title); }
    else toast(lastError || 'Could not open ' + a.title);
}

// ---------------- Inputs ----------------
async function openInputs() {
    openSheet('inputs');
    const list = document.getElementById('inputList');
    list.innerHTML = '<div class="empty">Loading…</div>';
    const r = await api('/tv/inputs');
    list.innerHTML = '';
    if (!r) { const d = document.createElement('div'); d.className = 'empty'; d.textContent = '❌ ' + lastError; list.append(d); return; }
    for (const inp of r.inputs) {
        const b = document.createElement('button');
        b.className = 'list-item' + (inp.appId && inp.appId === r.foreground ? ' current' : '');
        const text = document.createElement('div');
        text.className = 'grow';
        text.textContent = inp.label;
        b.append(iconImg(inp.id, 'ph', inp.label), text);
        if (inp.connected) { const badge = document.createElement('span'); badge.className = 'badge'; badge.textContent = 'Connected'; b.append(badge); }
        b.onclick = async () => {
            haptic();
            const ok = await api('/tv/input', 'POST', { id: inp.id });
            toast(ok ? 'Switched to ' + inp.label : (lastError || 'Could not switch input'));
            if (ok) closeSheets();
        };
        list.append(b);
    }
}

// ---------------- Sheets ----------------
function openSheet(name) {
    closeSheets();
    document.getElementById('sheet-' + name).classList.add('open');
    document.getElementById('scrim').classList.add('open');
}
function closeSheets() {
    document.querySelectorAll('.sheet.open').forEach(s => s.classList.remove('open'));
    document.getElementById('scrim').classList.remove('open');
}
// Drag the handle down to close
document.querySelectorAll('.sheet .handle').forEach(h => {
    let y0 = null;
    h.addEventListener('pointerdown', e => { y0 = e.clientY; h.setPointerCapture(e.pointerId); });
    h.addEventListener('pointermove', e => {
        if (y0 === null) return;
        const d = Math.max(0, e.clientY - y0);
        h.parentElement.style.transition = 'none';
        h.parentElement.style.transform = `translateY(${d}px)`;
    });
    h.addEventListener('pointerup', e => {
        const sheet = h.parentElement;
        sheet.style.transition = ''; sheet.style.transform = '';
        if (y0 !== null && e.clientY - y0 > 70) closeSheets();
        y0 = null;
    });
});
document.addEventListener('keydown', e => { if (e.key === 'Escape') closeSheets(); });

// ---------------- Keyboard & voice ----------------
async function sendText() {
    const input = document.getElementById('textInput');
    if (!input.value) return;
    const r = await api('/tv/text', 'POST', { text: input.value });
    toast(r ? 'Sent to TV' : (lastError || 'Could not send text'));
    if (r) input.value = '';
}

let recognition = null, listening = false;
(function initVoice() {
    const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
    if (!SR) return;
    recognition = new SR();
    recognition.lang = navigator.language || 'en-US';
    recognition.interimResults = false;
    recognition.onresult = async e => {
        const text = Array.from(e.results).map(r => r[0].transcript).join('');
        document.getElementById('voiceHint').textContent = 'Heard: ' + text;
        await api('/tv/text', 'POST', { text });
    };
    recognition.onerror = e => {
        document.getElementById('voiceHint').textContent = e.error === 'not-allowed'
            ? 'Microphone blocked. Voice needs HTTPS or localhost.' : 'Voice error: ' + e.error;
    };
    recognition.onend = () => { listening = false; document.getElementById('voiceBtn').classList.remove('listening'); };
})();

function toggleVoice() {
    const hint = document.getElementById('voiceHint');
    if (!recognition) { hint.textContent = 'Voice input is not supported in this browser.'; return; }
    if (listening) { recognition.stop(); return; }
    try {
        recognition.start();
        listening = true;
        document.getElementById('voiceBtn').classList.add('listening');
        hint.textContent = 'Listening…';
    } catch (e) { hint.textContent = 'Could not start voice input.'; }
}

// ---------------- Start ----------------
document.querySelectorAll('[data-hold]').forEach(el => bindHold(el, () => press(el.dataset.hold)));
document.getElementById('speed').value = settings.speed;
document.getElementById('scrollSpeed').value = settings.scrollSpeed;
document.getElementById('natural').checked = settings.natural;
document.getElementById('haptics').checked = settings.haptics;

window.addEventListener('load', () => {
    goToPage(settings.page || 0, false);
    onPageChange();
    openSocket();
    connectTV();
});
window.addEventListener('resize', () => goToPage(currentPage, false));
document.addEventListener('visibilitychange', () => {
    if (!document.hidden && (!ws || ws.readyState > 1)) openSocket();
});
