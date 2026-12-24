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
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description || '').slice(0, 150)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1560, height: 940, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(userInfo)});'OK'`);

// 1) 参数中心：打印机 / 目录两行
await send('Page.navigate', { url: 'http://127.0.0.1:5173/system' });
await sleep(7000);
await ev(`(function(){var t=Array.from(document.querySelectorAll('.el-tabs__item')).find(x=>x.innerText.indexOf('V2.0')>-1);if(t)t.click();return !!t})()`);
await sleep(1200);
await ev(`(function(){var r=Array.from(document.querySelectorAll('.el-table__row')).find(x=>x.innerText.indexOf('print.printer.name')>-1);if(r)r.scrollIntoView({block:'center'});return !!r})()`);
await sleep(700);
console.log('PRINTER_ROW_TEXT:', await ev(`(function(){var r=Array.from(document.querySelectorAll('.el-table__row')).find(x=>x.innerText.indexOf('print.printer.name')>-1);return r?r.innerText.replace(/\\s+/g,' '):'NONE'})()`));
await shot('D:/DownLoad/hms-parent/_verify/print-param-center.png');

// 2) 在检管理1：面板 + 打印
await send('Page.navigate', { url: 'http://127.0.0.1:5173/inspect-1' });
await sleep(9000);
await ev(`(function(){var cb=document.querySelector('tr.main-row td.c-idx input[type=checkbox]');if(cb&&!cb.checked)cb.click();return true})()`);
await sleep(600);
await ev(`document.querySelector('.pw-arrow .cv-zone').click()`);
await sleep(1100);
console.log('PANEL:', await ev(`(function(){var m=document.querySelector('.pp-mode'),d=document.querySelector('.pp-dest');return (m?m.innerText.replace(/\\s+/g,' '):'')+' || '+(d?d.innerText.replace(/\\s+/g,' '):'')})()`));
await shot('D:/DownLoad/hms-parent/_verify/print-panel-final.png');

await ev(`document.querySelectorAll('.el-message').forEach(n=>n.remove())`);
await ev(`(function(){var b=Array.from(document.querySelectorAll('.pp-f button')).find(x=>x.innerText.trim()==='开始打印');if(b)b.click();return !!b})()`);
const toasts = [];
for (let i = 0; i < 22; i++) {
  await sleep(500);
  const t = await ev(`Array.from(document.querySelectorAll('.el-message')).map(n=>n.innerText.trim()).join(' | ')`);
  if (t && !toasts.includes(t)) toasts.push(t);
  if (toasts.length && i > 8) break;
}
console.log('TOASTS:', JSON.stringify(toasts));
await shot('D:/DownLoad/hms-parent/_verify/print-toast-final.png');
console.log('ERRORS:', JSON.stringify(errs.slice(-4)));
process.exit(0);
