import fs from 'fs';
const PORT = 9333;
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
})).json();
const token = login.data.accessToken; const refresh = login.data.refreshToken || '';
const userInfo = JSON.stringify(login.data.userInfo || {});
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',JSON.stringify(${userInfo}));'OK'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/register' });
await sleep(9000);
// 关闭左下角阳性提醒，避免遮挡
await ev(`(function(){var b=Array.from(document.querySelectorAll('button,span,a')).find(x=>x.innerText.trim()==='全部关闭');if(b)b.click();return !!b;})()`);
await sleep(800);
await ev(`(function(){var cb=document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox');var on=document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox__input.is-checked');if(cb&&!on)cb.click();})()`);
await sleep(900);
console.log('TAG:', await ev(`(document.querySelector('.guide-engine-tag')||{}).innerText`));
console.log('GROUP:', await ev(`(document.querySelector('.jimu-print-group')||{}).innerText.replace(/\\n/g,' ')`));
await shot('D:/DownLoad/hms-parent/_verify/engine-jimu-toolbar.png');
// 顶部区域截图裁剪：滚动到表格顶部
await ev(`window.scrollTo(0,0)`);
ws.close(); process.exit(0);
