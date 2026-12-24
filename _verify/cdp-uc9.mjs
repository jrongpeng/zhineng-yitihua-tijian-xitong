import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register' }); await sleep(10000);
await ev(`(function(){var f=document.querySelector('.fold');if(!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`); await sleep(1200);
const b = JSON.parse(await ev(`(function(){var i=document.querySelector('.uc-box input');var r=i.getBoundingClientRect();return JSON.stringify({x:Math.round(r.x+r.width/2),y:Math.round(r.y+r.height/2)})})()`));
await send('Input.dispatchMouseEvent', { type:'mousePressed', x:b.x, y:b.y, button:'left', clickCount:1 });
await send('Input.dispatchMouseEvent', { type:'mouseReleased', x:b.x, y:b.y, button:'left', clickCount:1 });
await sleep(2000);
console.log('OPEN:', await ev(`document.querySelector('.uc-box').className + ' items=' + document.querySelectorAll('.uc-item').length`));
await shot('D:/DownLoad/hms-parent/_verify/uc-open2.png');
// 过滤
await send('Input.insertText', { text: '行业协会' }); await sleep(1000);
await ev(`(function(){var i=document.querySelector('.uc-box input');i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`); await sleep(600);
console.log('FILTER:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.uc-item')).map(x=>x.innerText.replace(/\s+/g,' ').slice(0,40)))`));
await shot('D:/DownLoad/hms-parent/_verify/uc-filter2.png');
// 清空再选
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='联调';i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`); await sleep(900);
console.log('SUGG:', await ev(`document.querySelectorAll('.uc-item').length`));
await ev(`(function(){var it=document.querySelector('.uc-item');it.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));return 1})()`); await sleep(1200);
console.log('TITLE:', await ev(`document.querySelector('h1')?.innerText.replace(/\s+/g,' ')`));
console.log('INPUT:', await ev(`document.querySelector('.uc-box input')?.value`));
await shot('D:/DownLoad/hms-parent/_verify/uc-picked2.png');
process.exit(0);
