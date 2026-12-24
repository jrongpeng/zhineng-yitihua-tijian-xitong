import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const urls=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Network.requestWillBeSent' && m.params.request.url.includes('/reg/packages')) urls.push(decodeURIComponent(m.params.request.url.split('?')[1]||'')); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
console.log('SETUP:', await ev(`(function(){var el=document.querySelector('.uc-box input').__vueParentComponent;var s=el.setupState;return JSON.stringify({hasForm:!!s.form, keys:Object.keys(s.form).slice(0,12), hasGo:typeof s.goStep})})()`));
await ev(`(function(){var c=document.querySelector('.uc-box input').__vueParentComponent.setupState;c.form.name='张三';c.form.sexFlag='1';c.form.birthday='1990-05-06';c.form.mobile='13800000000';c.form.idCardNo='340101199005060011';c.form.idCardType='1';return 1})()`);
await ev(`(function(){var c=document.querySelector('.uc-box input').__vueParentComponent.setupState;c.goStep(2);return 1})()`);
await sleep(2600);
console.log('PKGREQ:', JSON.stringify(urls));
console.log('ROWS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.candtable tbody tr')).slice(0,4).map(tr=>tr.innerText.replace(/\s+/g,' ').slice(0,45)))`));
console.log('TAGS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.unit-pkg-tag')).map(t=>t.parentElement.innerText.slice(0,26)))`));
await shot('D:/DownLoad/hms-parent/_verify/unit-pkg-first.png');
process.exit(0);
