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
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
// 选中“联调测试单位”
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='联调';i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`);
await sleep(900);
await ev(`(function(){var it=document.querySelector('.uc-item');if(!it)return 0;it.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));return 1})()`);
await sleep(800);
await shot('D:/DownLoad/hms-parent/_verify/uc-picked-1600.png');
console.log('TITLE1:', await ev(`document.querySelector('.hd h1').innerText.replace(/\s+/g,' ')`));
// 清除
await ev(`(function(){var x=document.querySelector('.uc-x');if(x)x.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));return 1})()`);
await sleep(700);
console.log('TITLE2:', await ev(`document.querySelector('.hd h1').innerText.replace(/\s+/g,' ')`));
await shot('D:/DownLoad/hms-parent/_verify/uc-cleared-1600.png');
process.exit(0);
