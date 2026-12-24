import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,200)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let s = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/uc-open.png', Buffer.from(s.data,'base64'));
console.log('PANEL:', await ev(`(function(){var p=document.querySelector('.uc-panel');var r=p.getBoundingClientRect();return JSON.stringify({x:Math.round(r.x),y:Math.round(r.y),w:Math.round(r.width),h:Math.round(r.height)})})()`));
console.log('PICK:', await ev(`(function(){var it=Array.from(document.querySelectorAll('.uc-item')).find(x=>x.innerText.includes('联调测试单位'));if(!it)return 'none';it.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));return 'ok'})()`));
await sleep(1000);
console.log('TITLE:', await ev(`document.querySelector('.hd h1')?.innerText`));
console.log('INPUT:', await ev(`document.querySelector('.uc-box input')?.value`));
console.log('TOAST:', await ev(`(document.querySelector('.el-message')||{}).innerText||''`));
s = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/uc-picked.png', Buffer.from(s.data,'base64'));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
