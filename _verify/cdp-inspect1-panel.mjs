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
let seq = 0; const pending = new Map();
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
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
// 打开下拉（点箭头区域 .cv-zone）
await ev(`(function(){var z=document.querySelector('.pw-arrow .cv-zone');if(z)z.click();return !!z})()`);
await sleep(900);
console.log('PANEL_VISIBLE:', await ev(`(function(){var p=document.querySelector('.pp-mode');if(!p)return 'NO_PANEL';var r=p.getBoundingClientRect();return r.width>0&&r.height>0?'YES '+Math.round(r.left)+','+Math.round(r.top):'HIDDEN';})()`));
await shot('D:/DownLoad/hms-parent/_verify/inspect1-print-panel2.png');
// 预览 → 等积木报表渲染
await ev(`(function(){var b=Array.from(document.querySelectorAll('.pp-f button')).find(x=>x.innerText.trim()==='预览');if(b)b.click();return !!b})()`);
await sleep(28000);
console.log('JIMU_FRAME:', await ev(`(function(){var f=document.querySelector('.pvd-frame');if(!f)return 'NO_FRAME';try{var d=f.contentDocument;if(!d||!d.body)return 'NO_DOC';return d.body.innerText.replace(/\\s+/g,' ').slice(0,160)}catch(e){return 'ERR '+e.message}})()`));
await shot('D:/DownLoad/hms-parent/_verify/inspect1-print-preview2.png');
process.exit(0);
