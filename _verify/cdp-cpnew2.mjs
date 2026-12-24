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
await ev(`(function(){var s=document.querySelector('.uc-box input').__vueParentComponent.setupState;s.form.sexFlag='1';s.pickerVisible=true;return 1})()`);
await sleep(4000);
console.log('DLG:', await ev(`(function(){var d=document.querySelector('.combo-picker');var t=d.querySelector('.el-table');var body=t.querySelector('.el-table__body-wrapper');var rows=Array.from(t.querySelectorAll('.el-table__body tr'));var br=body.getBoundingClientRect();return JSON.stringify({w:Math.round(d.getBoundingClientRect().width),h:Math.round(d.getBoundingClientRect().height),rows:rows.length,rowH:Math.round(rows[0].getBoundingClientRect().height),bodyH:Math.round(br.height),hScroll:body.scrollWidth>body.clientWidth})})()`));
// 勾选两行看选中态
await ev(`(function(){var rows=document.querySelectorAll('.combo-picker .el-table__body tr');rows[5].querySelector('.el-checkbox__original')?.click();rows[6].querySelector('.el-checkbox__original')?.click();return 1})()`);
await sleep(900);
await shot('D:/DownLoad/hms-parent/_verify/cp-new2.png');
console.log('SEL:', await ev(`document.querySelector('.cp-foot-sum')?.innerText`));
process.exit(0);
