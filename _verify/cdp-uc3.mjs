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
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register' }); await sleep(9500);
await ev(`(function(){var f=document.querySelector('.fold');if(f&&!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`); await sleep(800);
// 搜索“事业”验证过滤（用“健康行业协会”）
await ev(`(function(){var i=document.querySelector('.uc-box input');i.focus();i.value='行业协会';i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`);
await sleep(1500);
console.log('FILTERED:', await ev(`(function(){var p=document.querySelector('.uc-panel');return JSON.stringify({items:Array.from(p.querySelectorAll('.uc-item')).map(i=>i.innerText.replace(/\\s+/g,' ').slice(0,42)),h:Math.round(p.getBoundingClientRect().height)})})()`));
const s1 = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/uc-filter.png', Buffer.from(s1.data,'base64'));
// 清空搜索，选联调测试单位
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='';i.dispatchEvent(new Event('input',{bubbles:true}));i.focus();return 1})()`);
await sleep(1200);
console.log('PICK:', await ev(`(function(){var it=Array.from(document.querySelectorAll('.uc-item')).find(x=>x.innerText.includes('联调测试单位'));if(!it)return 'none';it.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));return 'ok'})()`));
await sleep(1200);
console.log('TITLE:', await ev(`document.querySelector('.hd h1')?.innerText`));
console.log('INPUT:', await ev(`document.querySelector('.uc-box input')?.value`));
console.log('STORE:', await ev(`JSON.stringify({unit:document.querySelector('.sum-meta')?.innerText.split('·')[0]})`));
const s2 = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/uc-final.png', Buffer.from(s2.data,'base64'));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
