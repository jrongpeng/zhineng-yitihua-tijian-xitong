import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,150)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
console.log('TITLE:', await ev('document.title'));
console.log('FOLD:', await ev(`(function(){var f=document.querySelector('.fold');if(f&&!f.classList.contains('open')){f.querySelector('.fold-hd').click();return 'opened'}return f?f.className:'no-fold'})()`));
await sleep(800);
console.log('BTN:', await ev(`(function(){var b=Array.from(document.querySelectorAll('.with-btn button')).find(x=>x.innerText.trim()==='选择');if(b){b.click();return 'clicked'}return 'none'})()`));
await sleep(2500);
console.log('DLG:', await ev(`(function(){var d=document.querySelector('.unit-pick-dlg');return d?d.innerText.replace(/\\s+/g,' ').slice(0,600):'NONE'})()`));
const { data } = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/unit-pick-new.png', Buffer.from(data,'base64'));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);

