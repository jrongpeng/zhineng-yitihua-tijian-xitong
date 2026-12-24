import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,140)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(w, h, file) {
  await send('Emulation.setDeviceMetricsOverride', { width: w, height: h, deviceScaleFactor: 1, mobile: false });
  await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register' }); await sleep(8000);
  await ev(`(function(){var f=document.querySelector('.fold');if(f&&!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`);
  await sleep(700);
  await ev(`(function(){var b=Array.from(document.querySelectorAll('.with-btn button')).find(x=>x.innerText.trim()==='选择');if(b)b.click();return 1})()`);
  await sleep(2400);
  console.log(w+'x'+h, await ev(`(function(){var d=document.querySelector('.unit-pick-dlg');if(!d)return 'NO-DLG';var r=d.getBoundingClientRect();var t=document.querySelector('.unit-pick-table');return JSON.stringify({dlg:[Math.round(r.width),Math.round(r.height)],top:Math.round(r.top),bodyH:t?Math.round(t.getBoundingClientRect().height):0,overflowX:document.documentElement.scrollWidth>window.innerWidth})})()`));
  const s = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(file, Buffer.from(s.data,'base64'));
}
await shot(1366, 768, 'D:/DownLoad/hms-parent/_verify/unit-pick-1366.png');
await shot(1024, 768, 'D:/DownLoad/hms-parent/_verify/unit-pick-1024.png');
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
