import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = []; const net = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,120));
  if (m.method === 'Network.responseReceived' && /print\/dispatch/.test(m.params.response.url)) net.push(m.params.response.status + ' dispatch');
};
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
// 勾选第 1 行
await ev(`(function(){var cb=document.querySelector('.el-table__body tr.el-table__row td .el-checkbox');if(cb&&!cb.classList.contains('is-checked'))cb.click();return true})()`);
await sleep(800);
console.log('CHECKED:', await ev(`document.querySelectorAll('.el-table__body tr.el-table__row td .el-checkbox.is-checked').length`));
await ev(`document.querySelectorAll('.el-message').forEach(n=>n.remove())`);
console.log('CLICK:', await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-print-group button')).find(x=>x.innerText.trim()==='打印');if(b){b.click();return 'clicked'}return 'no-button'})()`));
const toasts = [];
for (let i = 0; i < 20; i++) {
  await sleep(700);
  const t = await ev(`Array.from(document.querySelectorAll('.el-message')).map(n=>n.innerText.replace(/\\s+/g,' ').trim()).join(' | ')`);
  if (t && !toasts.includes(t)) toasts.push(t);
  if (toasts.length && i > 6) break;
}
console.log('TOASTS:', JSON.stringify(toasts));
const { data } = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/register-dispatch-toast.png', Buffer.from(data, 'base64'));
console.log('NET:', JSON.stringify(net));
console.log('ERRS:', JSON.stringify(errs.filter(e=>!/containerWidth/.test(e)).slice(-3)));
process.exit(0);
