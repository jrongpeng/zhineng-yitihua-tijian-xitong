import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
console.log('VIEW_BEFORE:', await ev(`JSON.stringify({w:innerWidth,h:innerHeight,dpr:devicePixelRatio})`));
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='';i.dispatchEvent(new Event('input',{bubbles:true}));i.dispatchEvent(new FocusEvent('focus'));return 1})()`);
await sleep(1200);
const s = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/uc-cur.png', Buffer.from(s.data, 'base64'));
console.log('ITEMS:', await ev(`document.querySelectorAll('.uc-item').length`));
process.exit(0);
