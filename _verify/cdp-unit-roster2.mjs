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
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 400) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });

const S = `document.querySelector('.ur1').__vueParentComponent.setupState`;
console.log('UNITS', await ev2(`(function(){const s=${S}; return s.units.map(function(u){return u.id+':'+u.name}).join(',')})()`));
console.log('SET', await ev2(`(function(){const s=${S}; const u=s.units.find(function(x){return x.name.indexOf('测试单位2')>=0}); s.selId=u.id; s.openId=u.id; s.subTab='roster';
  if (s.ensureRoster) s.ensureRoster(u); return 'set:'+u.id})()`));
await sleep(3500);
console.log('SUBROW', await ev2(`(function(){var r=document.querySelector('tr.subrow'); if(!r) return 'nosub'; return r.innerText.replace(/\\s+/g,' ').slice(0,120)})()`));
console.log('HEAD', await ev2(`(function(){var t=document.querySelector('table.sub-tb.pr'); if(!t) return 'notable'; return JSON.stringify({cols:[...t.querySelectorAll('thead th')].map(function(x){return x.innerText.trim()}), total:t.querySelectorAll('tbody tr').length, first:[...t.querySelectorAll('tbody tr')].slice(0,3).map(function(r){return [...r.querySelectorAll('td')].map(function(c){return c.innerText.trim()}).slice(0,9)})})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-roster-visitno.png');
process.exit(0);
