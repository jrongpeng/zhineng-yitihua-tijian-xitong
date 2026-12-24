import fs from 'fs';
const PORT = 9333;
// 0. 先拿新 token（旧 tab 的 token 可能已过期，导致列表为空）
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
})).json();
const token = login?.data?.accessToken || login?.data?.token;
const refresh = login?.data?.refreshToken || '';
const userInfo = JSON.stringify(login?.data?.userInfo || {});
console.log('LOGIN_TOKEN_LEN:', (token || '').length);

const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
if (!tab) { console.log('NO_5173_TAB'); process.exit(1); }
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
const consoleErrors = []; const pdfCalls = [];
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') consoleErrors.push(m.params.args.map(a => a.value ?? a.description ?? '').join(' ').slice(0, 200));
  if (m.method === 'Runtime.exceptionThrown') consoleErrors.push('EXC ' + (m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text || '').slice(0, 200));
  if (m.method === 'Network.responseReceived' && m.params.response.url.includes('/pdf-template/render')) pdfCalls.push(m.params.response.status + ' render');
};
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }

// 注入新 token
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2500);
console.log('INJECT:', await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',JSON.stringify(${userInfo}));'OK'`));

async function setParam(v) {
  return ev(`fetch('/admin/v2/param/save',{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+(localStorage.getItem('hms_token')||'')},body:JSON.stringify({key:'print.guide.engine',value:'${v}'})}).then(r=>r.json()).then(j=>j.code)`);
}
async function openRegister() {
  await send('Page.navigate', { url: 'http://127.0.0.1:5173/register' });
  await sleep(8000);
  const rows = await ev(`document.querySelectorAll('.el-table__body-wrapper tbody tr').length`);
  // 只在未勾选时点一次，避免二次点击取消选择
  await ev(`(function(){var cb=document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox');if(cb&&!document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox__input.is-checked'))cb.click();return !!cb;})()`);
  await sleep(900);
  return rows;
}
async function previewAndProbe(tag) {
  await ev(`(function(){var b=document.querySelector('.jimu-print-group .jimu-caret');if(b)b.click();})()`);
  await sleep(700);
  await ev(`(function(){var it=Array.from(document.querySelectorAll('.el-dropdown-menu__item')).find(i=>i.innerText.trim()==='预览');if(it)it.click();})()`);
  await sleep(13000);
  const out = {};
  out.label = await ev(`(document.querySelector('.guide-engine-tag')||{}).innerText`);
  out.title = await ev(`(document.querySelector('.jimu-preview-dlg .el-dialog__title')||{}).innerText`);
  out.meta = await ev(`(document.querySelector('.jimu-preview-meta')||{}).innerText`);
  out.src = await ev(`(document.querySelector('.jimu-preview-frame')||{}).src || ''`);
  out.hasSrcdoc = await ev(`(function(){var f=document.querySelector('.jimu-preview-frame');return !!(f&&f.getAttribute('srcdoc'));})()`);
  out.frameText = await ev(`(function(){var f=document.querySelector('.jimu-preview-frame');if(!f||!f.contentDocument)return 'NO_DOC';var t=f.contentDocument.body?f.contentDocument.body.innerText:'';return t.replace(/\\s+/g,' ').slice(0,220);})()`);
  await shot(`D:/DownLoad/hms-parent/_verify/engine-${tag}-preview.png`);
  return out;
}
async function closeDialog() {
  await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-preview-dlg .el-dialog__footer button')).find(x=>x.innerText.trim()==='关闭');if(b)b.click();})()`);
  await sleep(600);
}

console.log('SET_JIMU:', await setParam('JIMU'));
console.log('ROWS:', await openRegister());
console.log('JIMU_LABEL:', await ev(`(document.querySelector('.guide-engine-tag')||{}).innerText`));
console.log('JIMU_SELECTED:', await ev(`(document.querySelector('.reg-visitno')||{}).innerText`));
console.log('JIMU_PREVIEW:', JSON.stringify(await previewAndProbe('jimu')));
await closeDialog();
await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-print-group button')).find(x=>x.innerText.trim()==='打印');if(b)b.click();})()`);
await sleep(4500);
console.log('JIMU_PRINT_FRAME:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('iframe')).map(f=>f.src).filter(s=>s.includes('/jmreport/view')))`));
console.log('JIMU_TOAST:', await ev(`(document.querySelector('.el-message')||{}).innerText || ''`));

console.log('SET_ITEXT:', await setParam('ITEXT'));
await openRegister();
console.log('ITEXT_LABEL:', await ev(`(document.querySelector('.guide-engine-tag')||{}).innerText`));
console.log('ITEXT_PREVIEW:', JSON.stringify(await previewAndProbe('itext')));
console.log('ITEXT_PDF_CALLS:', JSON.stringify(pdfCalls.slice(-3)));
await closeDialog();
await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-print-group button')).find(x=>x.innerText.trim()==='打印');if(b)b.click();})()`);
await sleep(7000);
console.log('ITEXT_TOAST:', await ev(`(document.querySelector('.el-message')||{}).innerText || ''`));
console.log('ITEXT_PDF_CALLS_AFTER_PRINT:', JSON.stringify(pdfCalls.slice(-3)));
console.log('ITEXT_JIMU_FRAME_AFTER_PRINT:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('iframe')).map(f=>f.src).filter(s=>s.includes('/jmreport/view')))`));

console.log('SET_HTML:', await setParam('HTML'));
await openRegister();
console.log('HTML_LABEL:', await ev(`(document.querySelector('.guide-engine-tag')||{}).innerText`));
console.log('HTML_PREVIEW:', JSON.stringify(await previewAndProbe('html')));
await closeDialog();
await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-print-group button')).find(x=>x.innerText.trim()==='打印');if(b)b.click();})()`);
await sleep(4500);
console.log('HTML_PRINT_LOG:', await ev(`JSON.stringify((window.__hmsPrintLog||[]).slice(-2))`));
console.log('HTML_TOAST:', await ev(`(document.querySelector('.el-message')||{}).innerText || ''`));

console.log('SET_BACK_JIMU:', await setParam('JIMU'));
console.log('CONSOLE_ERRORS:', JSON.stringify(consoleErrors.slice(0, 6)));
ws.close(); process.exit(0);
