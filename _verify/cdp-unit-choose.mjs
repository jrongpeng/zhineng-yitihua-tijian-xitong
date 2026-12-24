import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,140)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
// 在弹窗第 3 行（联调测试单位）点“选择”
console.log('PICK:', await ev(`(function(){var rows=document.querySelectorAll('.unit-pick-table .el-table__body tr');var r=rows[2];if(!r)return 'no-row';var b=Array.from(r.querySelectorAll('button')).find(x=>x.innerText.includes('选择'));if(b){b.click();return 'clicked'}return 'no-btn'})()`));
await sleep(1200);
console.log('DLG_OPEN:', await ev(`!!document.querySelector('.unit-pick-dlg') && document.querySelector('.unit-pick-dlg').offsetParent!==null`));
console.log('UNIT_INPUT:', await ev(`(function(){var ins=Array.from(document.querySelectorAll('.with-btn input')).map(i=>i.value).filter(Boolean);return JSON.stringify(ins)})()`));
console.log('TOAST:', await ev(`(document.querySelector('.el-message')||{}).innerText||''`));
const shot = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/unit-pick-selected.png', Buffer.from(shot.data,'base64'));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
