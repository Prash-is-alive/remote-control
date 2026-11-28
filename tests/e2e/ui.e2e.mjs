// End-to-end test of the remote UI in headless Chrome.
// Needs both servers running (./start-server.sh). Every TV command the page tries to send (WebSocket
// messages and state-changing HTTP requests) is intercepted and recorded, so nothing reaches the TV.
//
//   node tests/e2e/ui.e2e.mjs [url]          default url: http://localhost:8080/
//   CHROME=/path/to/chrome node tests/e2e/ui.e2e.mjs
import { spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const URL = process.argv[2] || 'http://localhost:8080/';
const CHROME = process.env.CHROME || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const PORT = 9342;
const profile = mkdtempSync(join(tmpdir(), 'remote-e2e-'));
const chrome = spawn(CHROME, ['--headless=new', `--remote-debugging-port=${PORT}`, `--user-data-dir=${profile}`, '--no-first-run', 'about:blank'], { stdio: 'ignore' });
const cleanup = () => {
  try { chrome.kill('SIGKILL'); } catch { /* already gone */ }
  try { rmSync(profile, { recursive: true, force: true }); } catch { /* best effort */ }
};
process.on('exit', cleanup); process.on('uncaughtException', e => { console.error('TEST ERROR:', e.stack); cleanup(); process.exit(1); });
let pass = 0, fail = 0;
const check = (name, ok, detail = '') => { ok ? pass++ : fail++; console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  — ' + detail : ''}`); };
try {
  await new Promise(r=>setTimeout(r,2500));
  const tab = (await (await fetch(`http://127.0.0.1:${PORT}/json`)).json()).find(t=>t.type==='page');
  const ws = new WebSocket(tab.webSocketDebuggerUrl); let id=0; const pend=new Map(); const problems=[];
  const call=(m,p={})=>new Promise(r=>{const i=++id; pend.set(i,r); ws.send(JSON.stringify({id:i,method:m,params:p}));});
  ws.onmessage=e=>{const m=JSON.parse(e.data); if(m.id&&pend.has(m.id)){pend.get(m.id)(m.result);pend.delete(m.id);}
    if(m.method==='Runtime.exceptionThrown') problems.push('exception: '+(m.params.exceptionDetails.exception?.description||m.params.exceptionDetails.text));
    if(m.method==='Log.entryAdded' && m.params.entry.level==='error' && !/vibrate/.test(m.params.entry.text)) problems.push('console: '+m.params.entry.text);
    if(m.method==='Network.responseReceived' && m.params.response.status>=400) problems.push(`HTTP ${m.params.response.status} ${m.params.response.url}`);};
  await new Promise(r=>ws.onopen=r);
  const ev = async x => (await call('Runtime.evaluate',{expression:x,returnByValue:true,awaitPromise:true})).result.value;
  const sleep = ms=>new Promise(r=>setTimeout(r,ms));
  await call('Runtime.enable'); await call('Log.enable'); await call('Network.enable'); await call('Page.enable');
  await call('Page.addScriptToEvaluateOnNewDocument',{source:`
    window.__sent = []; window.__posts = [];
    const o = WebSocket.prototype.send;
    WebSocket.prototype.send = function (m) { if (m === 'p') return o.call(this, m); __sent.push(String(m)); };
    const f = window.fetch;
    window.fetch = (url, opts = {}) => {
      if ((opts.method || 'GET') !== 'GET') { __posts.push([String(url).replace(/^.*\\/api/, ''), opts.body || '']);
        return Promise.resolve(new Response('{"status":"success"}', { status: 200, headers: { 'Content-Type': 'application/json' } })); }
      return f(url, opts);
    };`});
  await call('Emulation.setDeviceMetricsOverride',{width:390,height:844,deviceScaleFactor:2,mobile:true});
  await call('Emulation.setTouchEmulationEnabled',{enabled:true,maxTouchPoints:5});
  await call('Page.navigate',{url:URL}); await sleep(3500);
  const sent = async () => { const s = await ev('JSON.stringify(__sent.splice(0))'); return JSON.parse(s); };
  const posts = async () => JSON.parse(await ev('JSON.stringify(__posts.splice(0))'));
  const T = (type, x, y) => call('Input.dispatchTouchEvent',{type, touchPoints: type==='touchEnd'||type==='touchCancel' ? [] : [{x,y}]});
  const at = (sel, fx=0.5, fy=0.5) => ev(`(()=>{const el=document.querySelector('${sel}'); if (el.closest('.sheet.open')) el.scrollIntoView({block:'nearest'}); const b=el.getBoundingClientRect(); return [b.x+b.width*${fx}, b.y+b.height*${fy}]})()`);
  const tap = async (sel, fx, fy) => { const [x,y] = await at(sel, fx, fy); await T('touchStart',x,y); await sleep(60); await T('touchEnd'); await sleep(350); };
  const open = async name => ev(`document.querySelector('.sheet.open')?.id === 'sheet-${name}'`);
  const closeAll = async () => { await call('Input.dispatchKeyEvent',{type:'keyDown',key:'Escape',code:'Escape',windowsVirtualKeyCode:27}); await call('Input.dispatchKeyEvent',{type:'keyUp',key:'Escape',code:'Escape',windowsVirtualKeyCode:27}); await sleep(600); };
  const menuSheet = async name => { await closeAll(); await tap('[data-sheet=menu]'); await sleep(150); await tap(`#sheet-menu [data-sheet=${name}]`); await sleep(name === 'about' ? 900 : 300); };

  // --- load
  check('page loads connected', await ev(`!!document.getElementById('nowTitle').textContent && document.getElementById('banner').hidden`), await ev(`document.getElementById('nowTitle').textContent`));
  const scripts = await ev(`performance.getEntriesByType('resource').filter(e=>e.name.includes('/js/')).length`);
  check('JavaScript loaded (production bundle or source modules)', scripts === 1 || scripts >= 25, scripts === 1 ? 'bundle' : `${scripts} modules`);
  check('two pages, left-handed layout by default', await ev(`document.querySelectorAll('.page').length === 2 && document.body.classList.contains('left-handed')`));

  // --- menu, search and every feature sheet
  await tap('[data-sheet=menu]'); check('menu opens', await open('menu'));
  await ev(`(()=>{const f=document.getElementById('menuSearch'); f.value='pointer'; f.dispatchEvent(new Event('input'))})()`);
  check('menu search finds "Pointer speed"', await ev(`[...document.querySelectorAll('#menuResults .menu-title')].some(t=>t.textContent==='Pointer speed')`));
  await ev(`(()=>{const f=document.getElementById('menuSearch'); f.value=''; f.dispatchEvent(new Event('input'))})()`);
  for (const sheet of ['keyboard', 'youtube', 'message', 'playback', 'sleep', 'tvkeys', 'about', 'settings']) {
    await menuSheet(sheet);
    check(`menu → ${sheet} sheet opens`, await open(sheet));
    if (sheet === 'about') check('About TV shows all sections', await ev(`document.querySelectorAll('#aboutBody .info-group').length`) === 6, `${await ev(`document.querySelectorAll('#aboutBody .info-group').length`)} sections`);
  }
  check('Settings shows "Paired with this TV"', await ev(`!document.getElementById('pairedRow').hidden && document.getElementById('unpairedRow').hidden`));
  await tap('#sheet-settings .back-btn'); check('back button returns to menu', await open('menu'));

  // --- unpair needs a second tap (request intercepted)
  await menuSheet('settings');
  await ev(`document.getElementById('unpairBtn').click()`);
  check('Unpair asks for confirmation first', (await ev(`document.getElementById('unpairBtn').textContent`)) === 'Confirm unpair' && (await posts()).length === 0);
  await ev(`document.querySelector('#unpairBtn').classList.remove('confirming'); document.querySelector('#unpairBtn').textContent='Unpair'`);
  await tap('#scrim', 0.5, 0.05); check('tapping outside closes the sheet', !(await ev(`!!document.querySelector('.sheet.open')`)));

  // --- apps and inputs sheets (read-only)
  await closeAll(); await tap('.bottombar [data-sheet=apps]'); await sleep(900);
  check('Apps sheet loads app tiles', await ev(`document.querySelectorAll('#appGrid .app-tile').length`) > 5, `${await ev(`document.querySelectorAll('#appGrid .app-tile').length`)} apps`);
  await tap('#scrim', 0.5, 0.05);
  await closeAll(); await tap('[data-action=inputs]'); await sleep(900);
  check('Inputs sheet lists inputs', await ev(`document.querySelectorAll('#inputList .list-item').length`) >= 1);
  await tap('#scrim', 0.5, 0.05);

  // --- number pad key
  await closeAll(); await tap('[data-sheet=numpad]'); await sleep(300); await sent();
  await tap('#sheet-numpad [data-press="5"]');
  check('number pad 5 → button 5', JSON.stringify(await sent()) === '["b 5"]');
  await tap('#scrim', 0.5, 0.05);

  // --- arrow pad: commit on lift, swipe presses nothing
  await closeAll(); await ev(`document.querySelectorAll('#dots button')[1].click()`); await sleep(800); await sent();
  const [ux, uy] = await at('#dpad', 0.5, 0.12);
  await T('touchStart', ux, uy); await sleep(80); const atDown = (await sent()).length; await T('touchEnd'); await sleep(250);
  check('arrow pad Up sends on lift only', atDown === 0 && JSON.stringify(await sent()) === '["b UP"]');
  const [cx, cy] = await at('#dpad');
  await T('touchStart', cx - 60, cy); for (let i = 1; i <= 12; i++) { await sleep(13); await T('touchMove', cx - 60 + 22 * i, cy); } await T('touchEnd'); await sleep(500);
  check('swipe from the arrow pad presses nothing and switches page', (await sent()).length === 0 && await ev(`document.querySelectorAll('#dots button')[0].classList.contains('active')`));

  // --- touchpad page: ◀ tap, hold cap, blind-click guard
  await sleep(300); await sent();
  await tap('.pad-arrows [data-hold=LEFT]');
  check('◀ tap → one Left', JSON.stringify(await sent()) === '["b LEFT"]');
  const [lx, ly] = await at('.pad-arrows [data-hold=LEFT]');
  await T('touchStart', lx, ly); await sleep(11000); const held = (await sent()).filter(m => m === 'b LEFT').length; await sleep(1500);
  check('◀ held without lifting stops at the 10 s limit', held > 50 && (await sent()).length === 0, `${held} repeats`);
  await T('touchEnd'); await sleep(200); await sent();
  const [px, py] = await at('#surface');
  await T('touchStart', px, py); await sleep(50); await T('touchEnd'); await sleep(300);
  const first = await sent();
  await T('touchStart', px, py); await sleep(50); await T('touchEnd'); await sleep(300);
  check('first touchpad tap after idle only shows the pointer; next tap clicks', !first.includes('c') && first.some(m => m.startsWith('m ')) && (await sent()).includes('c'));

  // --- volume rocker: tap steps, drag slides
  await tap('#volRocker [data-vol-step="1"]');
  check('VOL + tap → one Volume up', JSON.stringify(await sent()) === '["b VOLUMEUP"]');
  const [vx, vy] = await at('#volRocker');
  await T('touchStart', vx, vy); for (let i = 1; i <= 15; i++) { await sleep(25); await T('touchMove', vx, vy - 4 * i); } await sleep(150); await T('touchEnd'); await sleep(300);
  const vol = await sent();
  check('VOL drag sends levels, no button presses', vol.length > 2 && vol.every(m => m.startsWith('v ')), `${vol.length} level updates, last ${vol.at(-1)}`);

  // --- live typing (fields are focused via the keyboard sheet)
  await menuSheet('keyboard'); await sent();
  await ev(`(()=>{const f=document.getElementById('liveText'); for (const v of ['n','ne','net','netflx','netfl','netfli','netflix']) { f.value=v; f.dispatchEvent(new Event('input')); } document.querySelector('[data-action=enter]').click(); })()`);
  check('live typing sends minimal edits and Enter', JSON.stringify(await sent()) === JSON.stringify(['t n','t e','t t','t flx','d 1','t i','t x','k']));

  // --- message, youtube (requests intercepted)
  await tap('#sheet-keyboard .back-btn'); await sleep(300); await tap('#sheet-menu [data-sheet=message]'); await sleep(300);
  await ev(`(()=>{const f=document.getElementById('tvMessage'); f.value='Hello'; document.getElementById('tvMessageForm').requestSubmit(); })()`); await sleep(300);
  const msgPost = await posts();
  check('Message on TV posts the message and stays open', msgPost.length === 1 && msgPost[0][0] === '/tv/toast' && await open('message'));

  // --- drag a sheet down to dismiss
  const [hx, hy] = await at('#sheet-message .handle');
  await T('touchStart', hx, hy); for (let i = 1; i <= 4; i++) { await sleep(15); await T('touchMove', hx, hy + 20 * i); } await T('touchEnd'); await sleep(700);
  check('flicking a sheet down closes it', !(await ev(`!!document.querySelector('.sheet.open')`)));

  check('no exceptions, console errors or failed requests', problems.length === 0, problems.join(' | '));
  console.log(`\n${pass} passed, ${fail} failed`);
} finally { cleanup(); }
process.exit(fail ? 1 : 0);
