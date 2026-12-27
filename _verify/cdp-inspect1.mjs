import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 300) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });

// 直接跳到「在检管理1」路由（用 vue-router）
console.log('GO', await ev2(`(function(){var a=document.querySelector('#app').__vue_app__; var r=a.config.globalProperties.$router; r.push('/inspect-1'); return r.currentRoute.value.path})()`));
await sleep(4500);
console.log('PATH', await ev2(`location.hash`));
console.log('ROWS', await ev2(`(function(){var t=[...document.querySelectorAll('table')].pop(); if(!t) return 'notable'; return JSON.stringify([...t.querySelectorAll('tbody tr')].slice(0,5).map(function(r){return r.innerText.replace(/\\s+/g,' ').slice(0,110)}))})()`));
await shot('D:/DownLoad/hms-parent/_design/inspect-1-after.png');
process.exit(0);
