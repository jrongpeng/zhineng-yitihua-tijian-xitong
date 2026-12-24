import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,180)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register' }); await sleep(9000);
await ev(`(function(){var f=document.querySelector('.fold');if(f&&!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`); await sleep(700);
await ev(`document.querySelector('.unit-field .unit-select .el-select__wrapper').click()`); await sleep(1600);
console.log('PO:', await ev(`(function(){var p=document.querySelector('.unit-pick-po');if(!p)return 'none';var r=p.getBoundingClientRect();return JSON.stringify({w:Math.round(r.width),h:Math.round(r.height),bg:getComputedStyle(p.querySelector('.el-select-dropdown')||p).backgroundColor})})()`));
const s1 = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/unit-dropdown-open2.png', Buffer.from(s1.data,'base64'));
// 选中第 3 项（联调测试单位）
console.log('PICK:', await ev(`(function(){var os=Array.from(document.querySelectorAll('.unit-pick-po .el-select-dropdown__item'));var t=os.find(o=>o.innerText.includes('联调测试单位'));if(!t)return 'none';t.click();return 'clicked'})()`));
await sleep(1500);
console.log('TITLE:', await ev(`document.querySelector('.hd h1')?.innerText`));
console.log('SELECTED_TEXT:', await ev(`document.querySelector('.unit-field .unit-select .el-select__selected-item')?.innerText || document.querySelector('.unit-field .unit-select input')?.value`));
console.log('SUMMARY:', await ev(`document.querySelector('.sum-meta')?.innerText.replace(/\\s+/g,' ')`));
console.log('TOAST:', await ev(`(document.querySelector('.el-message')||{}).innerText||''`));
const s2 = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/unit-dropdown-picked.png', Buffer.from(s2.data,'base64'));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
