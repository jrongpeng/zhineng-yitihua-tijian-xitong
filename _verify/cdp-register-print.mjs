import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
const consoleErrors = []; const failed = [];
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') consoleErrors.push(m.params.args.map(a => a.value ?? a.description ?? '').join(' ').slice(0, 200));
  if (m.method === 'Runtime.exceptionThrown') consoleErrors.push('EXC ' + (m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text || '').slice(0, 200));
  if (m.method === 'Network.loadingFailed') failed.push(m.params.errorText);
};
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }

await send('Page.navigate', { url: 'http://127.0.0.1:5173/register' });
await sleep(7000);
console.log('URL:', await ev('location.href'));
console.log('HAS_PRINT_BTN:', await ev(`!!document.querySelector('.jimu-print-group')`));
console.log('BTN_TEXT:', await ev(`(document.querySelector('.jimu-print-group')||{}).innerText`));
console.log('ROWS:', await ev(`document.querySelectorAll('.el-table__body-wrapper tbody tr').length`));

// 勾选第一行
console.log('CHECK:', await ev(`(function(){var cb=document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox');if(!cb)return 'NO_CB';cb.click();return 'CLICKED';})()`));
await sleep(1200);
console.log('SELECTED:', await ev(`(document.querySelector('.reg-visitno')||{}).innerText`));

// 打开下拉，检查菜单
await ev(`(function(){var b=document.querySelector('.jimu-print-group .jimu-caret');if(b){b.click();return 'OK';}return 'NO';})()`);
await sleep(900);
console.log('MENU:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.el-dropdown-menu__item')).map(i=>i.innerText.trim()))`));
await shot('D:/DownLoad/hms-parent/_verify/register-print-dropdown.png');

// 点「预览」
await ev(`(function(){var it=Array.from(document.querySelectorAll('.el-dropdown-menu__item')).find(i=>i.innerText.trim()==='预览');if(it){it.click();return 'OK';}return 'NO';})()`);
await sleep(9000);
console.log('DIALOG:', await ev(`(function(){var d=document.querySelector('.jimu-preview-dlg');return d?d.innerText.replace(/\\n+/g,' | ').slice(0,200):'NO_DIALOG';})()`));
console.log('META:', await ev(`(document.querySelector('.jimu-preview-meta')||{}).innerText`));
console.log('IFRAME_SRC:', await ev(`(document.querySelector('.jimu-preview-frame')||{}).src`));
console.log('IFRAME_TEXT:', await ev(`(function(){var f=document.querySelector('.jimu-preview-frame');if(!f||!f.contentDocument)return 'NO_DOC';var t=f.contentDocument.body?f.contentDocument.body.innerText:'';return t.replace(/\\s+/g,' ').slice(0,260);})()`));
await sleep(4000);
console.log('REPORT_BAR_DISPLAY:', await ev(`(function(){var f=document.querySelector('.jimu-preview-frame');if(!f||!f.contentDocument)return 'NO_DOC';var b=f.contentDocument.querySelector('.ty-bar-container');return b?getComputedStyle(b).display:'NO_BAR';})()`));
console.log('REPORT_BODY:', await ev(`(function(){var f=document.querySelector('.jimu-preview-frame');if(!f||!f.contentDocument)return 'NO_DOC';var t=f.contentDocument.body?f.contentDocument.body.innerText:'';return t.replace(/\\s+/g,' ').slice(0,180);})()`));
await shot('D:/DownLoad/hms-parent/_verify/register-print-preview.png');

console.log('CONSOLE_ERRORS:', JSON.stringify(consoleErrors.slice(0, 5)));
console.log('FAILED_REQ:', JSON.stringify(failed.slice(0, 5)));
ws.close(); process.exit(0);
