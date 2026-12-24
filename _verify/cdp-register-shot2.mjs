import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
if (!tab) { console.log('NO_TAB'); process.exit(1); }
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,120)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1560, height: 940, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await send('Page.navigate', { url: 'http://127.0.0.1:5173/register' });
await sleep(9000);
console.log('ROWS:', await ev(`document.querySelectorAll('.el-table__body tr.el-table__row').length`));
await ev(`(function(){var cb=document.querySelector('.el-table__body tr.el-table__row td .el-checkbox');if(cb&&!cb.classList.contains('is-checked'))cb.click();return true})()`);
await sleep(900);
await ev(`document.querySelectorAll('.el-message').forEach(n=>n.remove())`);
console.log('CLICK:', await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-print-group button')).find(x=>x.innerText.trim()==='打印');if(b){b.click();return 'clicked'}return 'no-button'})()`));
let toast='';
for (let i=0;i<24;i++){ await sleep(700); toast = await ev(`Array.from(document.querySelectorAll('.el-message')).map(n=>n.innerText.replace(/\\s+/g,' ').trim()).join(' | ')`); if (toast) break; }
console.log('TOAST:', toast);
const { data } = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/register-dispatch-wide.png', Buffer.from(data,'base64'));
console.log('ERRS:', JSON.stringify(errs.filter(e=>!/containerWidth/.test(e)).slice(-2)));
process.exit(0);
