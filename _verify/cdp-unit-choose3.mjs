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
console.log('CONFIRM_BOX:', await ev(`(function(){var b=document.querySelector('.el-message-box');return b?b.innerText.replace(/\\s+/g,' ').slice(0,90):'none'})()`));
console.log('CONFIRM_OK:', await ev(`(function(){var b=document.querySelector('.el-message-box');if(!b)return 'no-box';var btn=Array.from(b.querySelectorAll('button')).find(x=>x.innerText.trim()==='确定');if(btn){btn.click();return 'ok-clicked'}return 'no-btn'})()`));
await sleep(1200);
console.log('DLG_CLOSED:', await ev(`!(document.querySelector('.unit-pick-dlg') && document.querySelector('.unit-pick-dlg').offsetParent!==null)`));
console.log('UNIT_INPUT:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.with-btn input')).map(i=>i.value).filter(Boolean))`));
// 再打开，勾“显示已结束/作废合同”，看条数与已结束状态
await ev(`(function(){var b=Array.from(document.querySelectorAll('.with-btn button')).find(x=>x.innerText.trim()==='选择');if(b)b.click();return 1})()`);
await sleep(2200);
console.log('CBCLICK:', await ev(`(function(){var c=document.querySelector('.unit-pick-bar .el-checkbox');if(!c)return 'no-cb';c.querySelector('input').click();return 'clicked'})()`));
await sleep(1600);
console.log('COUNT:', await ev(`(function(){var c=document.querySelector('.unit-pick-count');return c?c.innerText:'none'})()`));
console.log('STATUSES:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.unit-pick-table .el-table__body tr')).map(r=>{var t=r.querySelectorAll('td');return t[4]?t[4].innerText.trim():''}))`));
const box = JSON.parse(await ev(`(function(){var d=document.querySelector('.unit-pick-dlg');var r=d.getBoundingClientRect();return JSON.stringify({x:r.x,y:r.y,w:r.width,h:r.height})})()`));
const shot = await send('Page.captureScreenshot', { format: 'png', clip: { x: box.x, y: box.y, width: box.w, height: box.h, scale: 2 } });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/unit-pick-ended.png', Buffer.from(shot.data,'base64'));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
