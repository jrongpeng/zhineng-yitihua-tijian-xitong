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
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
// 1) 展开 + 全部 7 条
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='';i.dispatchEvent(new Event('input',{bubbles:true}));i.dispatchEvent(new FocusEvent('focus'));i.scrollIntoView({block:'center'});return 1})()`);
await sleep(1800);
console.log('S1:', await ev(`document.querySelectorAll('.uc-item').length`));
await shot('D:/DownLoad/hms-parent/_verify/uc-open3.png');
// 2) 搜索过滤
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='行业协会';i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`);
await sleep(900);
console.log('S2:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.uc-item')).map(x=>x.innerText.replace(/\s+/g,' ').slice(0,40)))`));
await shot('D:/DownLoad/hms-parent/_verify/uc-filter3.png');
// 3) 选“联调测试单位”
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='联调';i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`);
await sleep(900);
await ev(`(function(){var it=document.querySelector('.uc-item');if(!it)return 'none';it.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));return 'ok'})()`);
await sleep(1500);
console.log('TITLE:', await ev(`document.querySelector('.hd h1').innerText.replace(/\s+/g,' ')`));
console.log('INPUT:', await ev(`document.querySelector('.uc-box input').value`));
console.log('SUM:', await ev(`document.querySelector('.sum-meta')?.innerText.replace(/\s+/g,' ').slice(0,60)`));
await shot('D:/DownLoad/hms-parent/_verify/uc-picked3.png');
process.exit(0);
