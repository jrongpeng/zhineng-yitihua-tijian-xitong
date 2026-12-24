const PORT = 9333;
async function setParam(v) {
  const r = await fetch('http://127.0.0.1:8079/admin/v2/param/save', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ key: 'print.guide.engine', value: v })
  });
  return (await r.json()).code;
}
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
})).json();
const token = login.data.accessToken; const refresh = login.data.refreshToken || '';
const userInfo = JSON.stringify(login.data.userInfo || {});

const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = []; const pdfCalls = [];
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description || '').slice(0, 250)); if (m.method === 'Network.responseReceived' && m.params.response.url.includes('/pdf-template/render')) pdfCalls.push(m.params.response.status); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const fs = await import('fs');
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }

await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',JSON.stringify(${userInfo}));'OK'`);
console.log('SET_ITEXT:', await setParam('ITEXT'));
await send('Page.navigate', { url: 'http://127.0.0.1:5173/register' });
await sleep(9000);
console.log('LABEL:', await ev(`(document.querySelector('.guide-engine-tag')||{}).innerText`));
await ev(`(function(){var cb=document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox');var on=document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox__input.is-checked');if(cb&&!on)cb.click();return !!on;})()`);
await sleep(900);
// 预览
await ev(`(function(){var b=document.querySelector('.jimu-print-group .jimu-caret');if(b)b.click();})()`);
await sleep(700);
await ev(`(function(){var it=Array.from(document.querySelectorAll('.el-dropdown-menu__item')).find(i=>i.innerText.trim()==='预览');if(it)it.click();})()`);
await sleep(14000);
console.log('TITLE:', await ev(`(document.querySelector('.jimu-preview-dlg .el-dialog__title')||{}).innerText`));
console.log('SRC:', await ev(`(document.querySelector('.jimu-preview-frame')||{}).src || ''`));
console.log('PDF_CALLS:', JSON.stringify(pdfCalls));
await shot('D:/DownLoad/hms-parent/_verify/engine-itext-preview.png');
// 关闭
await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-preview-dlg .el-dialog__footer button')).find(x=>x.innerText.trim()==='关闭');if(b)b.click();})()`);
await sleep(700);
// 打印
await ev(`(function(){var b=document.querySelectorAll('.jimu-print-group button')[0];if(b)b.click();})()`);
await sleep(2500);
console.log('TOAST:', await ev(`Array.from(document.querySelectorAll('.el-message')).map(m=>m.innerText.trim())`));
console.log('PDF_CALLS_AFTER:', JSON.stringify(pdfCalls));
console.log('JIMU_FRAMES:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('iframe')).map(f=>f.src).filter(s=>s.includes('jmreport')))`));
console.log('ERRS:', JSON.stringify(errs.slice(0, 3)));
console.log('RESET:', await setParam('JIMU'));
ws.close(); process.exit(0);
