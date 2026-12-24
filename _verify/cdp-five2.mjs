import fs from 'fs';
const PORT = 9334;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Log.enable');
const errs = [];
ws.addEventListener('message', (ev) => { const m = JSON.parse(ev.data); if (m.method === 'Runtime.exceptionThrown') errs.push(JSON.stringify(m.params.exceptionDetails.text)); if (m.method === 'Log.entryAdded' && m.params.entry.level === 'error') errs.push(m.params.entry.text); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
const url = 'file:///D:/DownLoad/hms-parent/_design/' + encodeURIComponent('新增团体报告-五版排版.html');
await send('Page.navigate', { url }); await sleep(1800);
for (const v of [1,2,3,4,5]) {
  await ev(`document.querySelector('.switch button[data-v="${v}"]').click()`);
  await sleep(350);
  const info = await ev(`(function(){var d=document.querySelector('.dlg');var over=[...document.querySelectorAll('.ttscroll')].map(function(e){return e.scrollWidth-e.clientWidth});return JSON.stringify({dlg:Math.round(d.getBoundingClientRect().width)+'x'+Math.round(d.getBoundingClientRect().height),pageH:document.body.scrollHeight,tableOverflow:over})})()`);
  console.log('v'+v, info);
  await shot(`D:/DownLoad/hms-parent/_design/v${v}.png`);
}
console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
