import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && t.url.includes('127.0.0.1:5173'));
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 300) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });

console.log('ROUTER', await ev2(`(function(){var a=document.querySelector('#app').__vue_app__; window.__r=a.config.globalProperties.$router; return window.__r.currentRoute.value.path})()`));
await ev2(`window.__r.push('/md/item')`);
await sleep(2500);
console.log('PATH', await ev2(`window.__r.currentRoute.value.path`));
console.log('TITLE', await ev2(`document.querySelector('.page-title,.el-page-header,h2,h3')?.innerText || document.title`));
// 找行内删除
console.log('DELBTN', await ev2(`(function(){var bs=[...document.querySelectorAll('button,a,.el-button')].filter(function(b){return /删除/.test(b.innerText||'')}); return bs.length + ' :: ' + bs.slice(0,4).map(function(b){return b.className.split(' ')[0]+':'+b.innerText.trim()}).join(',')})()`));
console.log('CLICK', await ev2(`(function(){var bs=[...document.querySelectorAll('button,a,.el-button')].filter(function(b){return /删除/.test(b.innerText||'') && b.offsetParent}); if(!bs.length) return 'none'; bs[0].click(); return 'ok'})()`));
await sleep(1000);
console.log('BOX', await ev2(`(function(){const b=document.querySelector('.el-message-box'); if(!b) return 'NO_BOX';
 const r=b.getBoundingClientRect(); const cs=getComputedStyle(b);
 return JSON.stringify({w:Math.round(r.width),h:Math.round(r.height),radius:cs.borderRadius,title:b.querySelector('.el-message-box__title').innerText,msg:b.querySelector('.el-message-box__message').innerText,status:getComputedStyle(b.querySelector('.el-message-box__status')||document.body).display,btns:[...b.querySelectorAll('.el-message-box__btns button')].map(function(x){var c=getComputedStyle(x);return x.innerText.trim()+'|'+c.backgroundColor})})})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-new-5.png');
await ev2(`(function(){var bs=[...document.querySelectorAll('.el-message-box__btns button')]; if(bs[0]) bs[0].click(); return 'cancel'})()`);
await sleep(500);
process.exit(0);
