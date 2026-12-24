import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description || '').slice(0, 250)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }

const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
})).json();
const token = login.data.accessToken; const refresh = login.data.refreshToken || '';
const userInfo = JSON.stringify(login.data.userInfo || {});
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',JSON.stringify(${userInfo}));'OK'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/system' });
await sleep(6000);
// 切到「V2.0 参数中心」
console.log('TABS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.el-tabs__item')).map(t=>t.innerText.trim()))`));
await ev(`(function(){var t=Array.from(document.querySelectorAll('.el-tabs__item')).find(x=>x.innerText.indexOf('参数中心')>-1);if(t)t.click();})()`);
await sleep(2500);
console.log('ROW:', await ev(`(function(){var trs=Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr'));var r=trs.find(t=>t.innerText.indexOf('print.guide.engine')>-1);return r?r.innerText.replace(/\\s+/g,' | ').slice(0,180):'NO_ROW';})()`));
console.log('ROWS_TOTAL:', await ev(`document.querySelectorAll('.el-table__body-wrapper tbody tr').length`));
// 打开该行的下拉，读取可选项
await ev(`(function(){var trs=Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr'));var r=trs.find(t=>t.innerText.indexOf('print.guide.engine')>-1);if(r){var s=r.querySelector('.el-select');if(s)s.click();}})()`);
await sleep(1200);
console.log('OPTIONS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.el-select-dropdown__item')).map(i=>i.innerText.trim()).filter(Boolean))`));
await shot('D:/DownLoad/hms-parent/_verify/engine-param-center.png');
// 选择 iText 并保存
console.log('PICK:', await ev(`(function(){var it=Array.from(document.querySelectorAll('.el-select-dropdown__item')).find(i=>i.innerText.indexOf('iText')>-1);if(!it)return 'NO_OPT';it.click();return 'OK';})()`));
await sleep(800);
console.log('SAVE:', await ev(`(function(){var trs=Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr'));var r=trs.find(t=>t.innerText.indexOf('print.guide.engine')>-1);if(!r)return 'NO_ROW';var b=Array.from(r.querySelectorAll('button')).find(x=>x.innerText.trim()==='保存');if(!b)return 'NO_BTN';b.click();return 'CLICKED';})()`));
await sleep(1800);
console.log('TOAST:', await ev(`Array.from(document.querySelectorAll('.el-message')).map(m=>m.innerText.trim())`));
console.log('BACKEND:', await ev(`fetch('/admin/v2/print/guide-engine').then(r=>r.json()).then(j=>j.data.engine+'/'+j.data.engineLabel)`));
// 复原为积木报表
await ev(`(function(){var trs=Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr'));var r=trs.find(t=>t.innerText.indexOf('print.guide.engine')>-1);if(r){var s=r.querySelector('.el-select');if(s)s.click();}})()`);
await sleep(1000);
await ev(`(function(){var it=Array.from(document.querySelectorAll('.el-select-dropdown__item')).find(i=>i.innerText.indexOf('积木报表')>-1);if(it)it.click();})()`);
await sleep(700);
await ev(`(function(){var trs=Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr'));var r=trs.find(t=>t.innerText.indexOf('print.guide.engine')>-1);var b=r&&Array.from(r.querySelectorAll('button')).find(x=>x.innerText.trim()==='保存');if(b)b.click();})()`);
await sleep(1500);
console.log('BACKEND_AFTER_RESET:', await ev(`fetch('/admin/v2/print/guide-engine').then(r=>r.json()).then(j=>j.data.engine)`));
console.log('ERRS:', JSON.stringify(errs.slice(0, 3)));
ws.close(); process.exit(0);
