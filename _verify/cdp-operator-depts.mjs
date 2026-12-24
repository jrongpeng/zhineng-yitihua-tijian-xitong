import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description || '').slice(0, 200)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 950, deviceScaleFactor: 2, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }

const OPEN_MENU = "(function(){var it=Array.from(document.querySelectorAll('.el-menu-item, li, a')).find(x=>x.innerText.trim()==='主数据·操作人员');if(!it)return 'NO_MENU';it.click();return 'CLICKED';})()";
const DEPT = "(function(){var its=Array.from(document.querySelectorAll('.el-dialog .el-form-item'));var it=its.find(x=>x.innerText.indexOf('可检科室')>-1);return it||null;})()";
const clickBtn = (label) => "(function(){var its=Array.from(document.querySelectorAll('.el-dialog .el-form-item'));var it=its.find(x=>x.innerText.indexOf('可检科室')>-1);if(!it)return 'NO_ITEM';var b=Array.from(it.querySelectorAll('button')).find(x=>x.innerText.trim()==='" + label + "');if(!b)return 'NO_BTN';b.click();return 'OK';})()";
const STAT = "(function(){var its=Array.from(document.querySelectorAll('.el-dialog .el-form-item'));var it=its.find(x=>x.innerText.indexOf('可检科室')>-1);if(!it)return 'NO_ITEM';return it.querySelectorAll('.el-tag').length + ' | ' + (it.innerText.match(/已选[^\\n]*/)||[''])[0];})()";
const OPEN_EDIT = "(function(){var trs=Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr'));var r=trs.find(t=>t.innerText.indexOf('admin')>-1);if(!r)return 'NO_ROW';var b=Array.from(r.querySelectorAll('button')).find(x=>x.innerText.trim()==='编辑');if(!b)return 'NO_BTN';b.click();return 'OK';})()";

await send('Page.navigate', { url: 'http://127.0.0.1:5173/md/operator' });
await sleep(4500);
await ev("(function(){var g=Array.from(document.querySelectorAll('.el-sub-menu__title')).find(x=>x.innerText.indexOf('主数据管理')>-1);if(g)g.click();})()");
await sleep(1200);
console.log('MENU: skip');
await sleep(5000);
console.log('URL:', await ev('location.href'));
console.log('ROWS:', await ev("JSON.stringify(Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr')).map(r=>r.innerText.replace(/\\s+/g,' | ').slice(0,140)))"));

console.log('EDIT:', await ev(OPEN_EDIT));
await sleep(2600);
console.log('TITLE:', await ev("(document.querySelector('.el-dialog__title')||{}).innerText"));
console.log('DEPT:', await ev("(function(){var its=Array.from(document.querySelectorAll('.el-dialog .el-form-item'));var it=its.find(x=>x.innerText.indexOf('可检科室')>-1);if(!it)return 'NO_ITEM';var tags=Array.from(it.querySelectorAll('.el-tag')).map(t=>t.innerText.trim());return JSON.stringify({tags:tags.length,first:tags.slice(0,6),hint:(it.innerText.match(/已选[^\\n]*/)||[''])[0],buttons:Array.from(it.querySelectorAll('button')).map(b=>b.innerText.trim())});})()"));
await shot('D:/DownLoad/hms-parent/_verify/operator-inspect/op-dialog-all.png');

console.log('CLEAR:', await ev(clickBtn('清空')));
await sleep(700);
console.log('AFTER_CLEAR:', await ev(STAT));
console.log('ALL:', await ev(clickBtn('全选')));
await sleep(900);
console.log('AFTER_ALL:', await ev(STAT));
await shot('D:/DownLoad/hms-parent/_verify/operator-inspect/op-dialog-selectall.png');

await ev("(function(){var its=Array.from(document.querySelectorAll('.el-dialog .el-form-item'));var it=its.find(x=>x.innerText.indexOf('可检科室')>-1);if(!it)return;var s=it.querySelector('.el-select');if(s)s.click();})()");
await sleep(1200);
console.log('DROPDOWN:', await ev("JSON.stringify({header:(document.querySelector('.el-select-dropdown .sel-all-bar')||{}).innerText,count:document.querySelectorAll('.el-select-dropdown__item').length})"));
await shot('D:/DownLoad/hms-parent/_verify/operator-inspect/op-dialog-dropdown.png');
console.log('ERRS:', JSON.stringify(errs.slice(0, 3)));
ws.close(); process.exit(0);
