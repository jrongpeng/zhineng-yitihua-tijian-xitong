import fs from 'fs';
const PORT = 9334;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const errs = [];
ws.addEventListener('message', (ev) => { const m = JSON.parse(ev.data); if (m.method === 'Runtime.exceptionThrown') errs.push(m.params.exceptionDetails.text + ' ' + (m.params.exceptionDetails.exception?.description || '')); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 300) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
await send('Page.navigate', { url: 'file:///D:/DownLoad/hms-parent/_design/' + encodeURIComponent('支付方确认弹窗-五版排版.html') });
await sleep(1600);
for (const v of [1, 2, 3, 4, 5]) {
  await ev2(`document.querySelector('#switch button[data-v="${v}"]').click()`);
  await sleep(350);
  const info = await ev2(`(function(){var d=document.querySelector('#v${v} .dlg, #v${v} .drawer');var r=d.getBoundingClientRect();
    var over=[...document.querySelectorAll('#v${v} table')].map(function(t){return t.scrollWidth-t.clientWidth});
    return JSON.stringify({w:Math.round(r.width),h:Math.round(r.height),x:Math.round(r.left),y:Math.round(r.top),over:over,pageH:document.body.scrollHeight})})()`);
  console.log('v' + v, info);
  await shot(`D:/DownLoad/hms-parent/_design/pay5-v${v}.png`);
}
console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
