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
await ev(`(function(){var f=document.querySelector('.fold');if(!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`); await sleep(900);
// 展开下拉，看排序与“已过期合同不出现在列表”
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='';i.dispatchEvent(new Event('input',{bubbles:true}));i.dispatchEvent(new FocusEvent('focus'));return 1})()`);
await sleep(1600);
console.log('LIST:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.uc-item')).map(x=>x.innerText.replace(/\s+/g,' ').slice(0,52)))`));
// 搜索已过期合同 HT-2026-002（2026-09-30 到期）应搜不到
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='HT-2026-002';i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`);
await sleep(800);
console.log('EXPIRED_HIT:', await ev(`document.querySelectorAll('.uc-item').length + ' | empty=' + (document.querySelector('.uc-empty')?document.querySelector('.uc-empty').innerText:'')`));
await shot('D:/DownLoad/hms-parent/_verify/units-expired-hidden.png');
// 选 HT-2026-001
await ev(`(function(){var i=document.querySelector('.uc-box input');i.value='HT-2026-001';i.dispatchEvent(new Event('input',{bubbles:true}));return 1})()`);
await sleep(700);
await ev(`(function(){var it=document.querySelector('.uc-item');if(!it)return 0;it.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));return 1})()`);
await sleep(1200);
console.log('PICKED:', await ev(`document.querySelector('.uc-box input').value`));
// 下一步：选套餐
await ev(`(function(){var b=Array.from(document.querySelectorAll('button')).find(x=>x.innerText.includes('下一步：选套餐'));if(b)b.click();return 1})()`);
await sleep(2500);
console.log('PKGROWS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.candtable tbody tr')).slice(0,5).map(tr=>tr.innerText.replace(/\s+/g,' ').slice(0,60)))`));
await shot('D:/DownLoad/hms-parent/_verify/unit-pkg-first.png');
process.exit(0);
