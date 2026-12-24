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
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await ev(`document.body.click()`); await sleep(600);
await ev(`document.querySelector('.unit-field .unit-select .el-select__wrapper').click()`);
await sleep(3500);
console.log(await ev(`(function(){var p=document.querySelector('.unit-pick-po');if(!p)return 'no-po';var dd=p.querySelector('.el-select-dropdown');var r=p.getBoundingClientRect();var d=dd.getBoundingClientRect();return JSON.stringify({cls:p.className,po:[Math.round(r.width),Math.round(r.height)],dd:[Math.round(d.width),Math.round(d.height)],dovf:getComputedStyle(dd).overflow,ddbg:getComputedStyle(dd).backgroundColor})})()`));
const s = await send('Page.captureScreenshot', { format: 'png' });
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/unit-dropdown-open3.png', Buffer.from(s.data,'base64'));
process.exit(0);
