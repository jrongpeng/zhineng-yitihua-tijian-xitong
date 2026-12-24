import fs from 'fs';
const PORT = 9333;
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: 'admin', password: '123456' }) })).json();
const token = login?.data?.accessToken, refresh = login?.data?.refreshToken || '', user = JSON.stringify(login?.data?.userInfo || {});
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,150)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1560, height: 1000, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' }); await sleep(1800);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(user)});'OK'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register2' }); await sleep(9000);
console.log('URL:', await ev('location.href'));
console.log('BTN:', await ev(`(function(){var b=Array.from(document.querySelectorAll('button')).find(x=>x.innerText.trim()==='选择');if(b){b.click();return 'clicked'}return 'none'})()`));
await sleep(2500);
console.log('DLG:', await ev(`(function(){var d=document.querySelector('.unit-pick-dlg');return d?d.innerText.replace(/\\s+/g,' ').slice(0,400):'NONE'})()`));
const { data } = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/unit-pick-new.png', Buffer.from(data,'base64'));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
