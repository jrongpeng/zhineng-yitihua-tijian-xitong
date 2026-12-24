import fs from 'fs';
const PORT = 9333;
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
})).json();
const token = login?.data?.accessToken;
const refresh = login?.data?.refreshToken || '';
const userInfo = JSON.stringify(login?.data?.userInfo || {});
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
if (!tab) { console.log('NO_5173_TAB'); process.exit(1); }
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = []; const net = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description || '').slice(0, 150));
  if (m.method === 'Network.responseReceived' && /print\/(dispatch|settings|printers)/.test(m.params.response.url)) net.push(m.params.response.status + ' ' + m.params.response.url.split('/admin/v2/')[1]);
};
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1560, height: 940, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(userInfo)});'OK'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/inspect-1' });
await sleep(9000);
await ev(`(function(){var cb=document.querySelector('tr.main-row td.c-idx input[type=checkbox]');if(cb&&!cb.checked)cb.click();return true})()`);
await sleep(700);
await ev(`document.querySelector('.pw-arrow .cv-zone').click()`);
await sleep(1200);
console.log('DEST_LINE:', await ev(`(function(){var d=document.querySelector('.pp-dest');return d?d.innerText.replace(/\\s+/g,' '):'NONE'})()`));
await shot('D:/DownLoad/hms-parent/_verify/print-dest-panel.png');

// 开始打印：逐秒采样 toast
await ev(`document.querySelectorAll('.el-message').forEach(n=>n.remove())`);
const toasts = [];
await ev(`(function(){var b=Array.from(document.querySelectorAll('.pp-f button')).find(x=>x.innerText.trim()==='开始打印');if(b)b.click();return !!b})()`);
for (let i = 0; i < 20; i++) {
  await sleep(600);
  const t = await ev(`Array.from(document.querySelectorAll('.el-message')).map(n=>n.innerText.trim()).join(' | ')`);
  if (t && !toasts.includes(t)) toasts.push(t);
  if (toasts.length && i > 6) break;
}
console.log('TOASTS:', JSON.stringify(toasts));
await shot('D:/DownLoad/hms-parent/_verify/print-dest-toast.png');
console.log('NET:', JSON.stringify(net.slice(-8)));
console.log('ERRORS:', JSON.stringify(errs.slice(-4)));
process.exit(0);
