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
async function setParam(v) { return ev(`fetch('/admin/v2/param/save',{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+(localStorage.getItem('hms_token')||'')},body:JSON.stringify({key:'print.guide.engine',value:'${v}'})}).then(r=>r.json()).then(j=>j.code)`); }
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(userInfo)});'OK'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/inspect-1' });
await sleep(9000);
await ev(`(function(){var cb=document.querySelector('tr.main-row td.c-idx input[type=checkbox]');if(cb&&!cb.checked)cb.click();return true})()`);
await sleep(700);

for (const eng of ['ITEXT', 'HTML']) {
  await setParam(eng); await sleep(400);
  await ev(`(function(){var z=document.querySelector('.pw-arrow .cv-zone');if(z&&!document.querySelector('.pp-mode'))z.click();return true})()`);
  await sleep(900);
  await shot(`D:/DownLoad/hms-parent/_verify/inspect1-panel-${eng.toLowerCase()}.png`);
  await ev(`(function(){var b=Array.from(document.querySelectorAll('.pp-f button')).find(x=>x.innerText.trim()==='预览');if(b)b.click();return !!b})()`);
  await sleep(eng === 'ITEXT' ? 9000 : 6000);
  const info = await ev(`(function(){var d=document.querySelector('.pvd');if(!d)return 'NO_DLG';var f=document.querySelector('.pvd-frame');var t='';try{t=f.contentDocument.body.innerText.replace(/\\s+/g,' ').slice(0,150)}catch(e){t='PDF/BLOB'}return JSON.stringify({head:d.querySelector('.pvd-h').innerText.replace(/\\s+/g,' '),tabs:Array.from(document.querySelectorAll('.pvd-tab')).map(x=>x.innerText.trim()),src:(f&&f.src||'').slice(0,60),srcdoc:!!(f&&f.getAttribute('srcdoc')),text:t});})()`);
  console.log('==', eng, info);
  await shot(`D:/DownLoad/hms-parent/_verify/inspect1-preview-${eng.toLowerCase()}.png`);
  // 试用「打印当前单据」
  await ev(`(function(){var b=Array.from(document.querySelectorAll('.pvd-f button')).find(x=>x.innerText.trim()==='打印当前单据');if(b)b.click();return !!b})()`);
  await sleep(2600);
  console.log('   toast:', await ev(`Array.from(document.querySelectorAll('.el-message')).map(n=>n.innerText.trim()).join('|')`));
  await ev(`(function(){var b=Array.from(document.querySelectorAll('.pvd-f button')).find(x=>x.innerText.trim()==='关闭');if(b)b.click();return !!b})()`);
  await sleep(700);
}
await setParam('JIMU');
console.log('RESTORE:', await ev(`fetch('/admin/v2/print/guide-engine').then(r=>r.json()).then(j=>j.data.engine)`));
console.log('ERRORS:', JSON.stringify(errs.slice(-5)));
process.exit(0);
