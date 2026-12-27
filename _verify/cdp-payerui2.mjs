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
const errs = [];
ws.addEventListener('message', (ev) => { const m = JSON.parse(ev.data); if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.text || '') + ' ' + (m.params.exceptionDetails.exception?.description || '')); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 300) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });

// 关掉可能残留的弹窗
await ev2(`(function(){document.querySelectorAll('.el-message-box__headerbtn').forEach(function(b){b.click()}); document.querySelectorAll('.pc-x').forEach(function(b){b.click()}); return 'clean'})()`);
await sleep(500);

// 提示型 prompt：点「统一折扣」
console.log('CLICK折扣', await ev2(`(function(){var bs=[...document.querySelectorAll('button')]; var t=bs.find(function(b){return b.innerText.trim()==='统一折扣'}); if(!t) return 'not found'; t.click(); return 'clicked'})()`));
await sleep(1000);
console.log('PROMPT', await ev2(`(function(){const b=document.querySelector('.el-message-box'); if(!b) return 'NO_BOX';
  const r=b.getBoundingClientRect(); const cs=getComputedStyle(b);
  const btns=[...b.querySelectorAll('.el-message-box__btns button')];
  return JSON.stringify({w:Math.round(r.width),h:Math.round(r.height),radius:cs.borderRadius,
    title:b.querySelector('.el-message-box__title').innerText,
    msg:b.querySelector('.el-message-box__message').innerText,
    hasInput:!!b.querySelector('.el-message-box__input'),
    inputH:(function(){var i=b.querySelector('.el-input__wrapper'); return i?Math.round(i.getBoundingClientRect().height):0})(),
    btns:btns.map(function(x){var c=getComputedStyle(x);return {t:x.innerText.trim(),bg:c.backgroundColor,color:c.color,mlr:c.marginRight}})})})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-new-4.png');
await ev2(`(function(){var bs=[...document.querySelectorAll('.el-message-box__btns button')]; if(bs[0]) bs[0].click(); return 'cancel'})()`);
await sleep(700);

// 删除类确认（danger 文案）
console.log('CLICK删除', await ev2(`(function(){var bs=[...document.querySelectorAll('.link-del')]; if(!bs.length) return 'no row'; bs[0].click(); return 'clicked'})()`));
await sleep(900);
console.log('DEL', await ev2(`(function(){const b=document.querySelector('.el-message-box'); if(!b) return 'NO_BOX';
  return JSON.stringify({title:b.querySelector('.el-message-box__title').innerText, msg:b.querySelector('.el-message-box__message').innerText,
   btns:[...b.querySelectorAll('.el-message-box__btns button')].map(function(x){return x.innerText.trim()})})})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-new-5.png');
await ev2(`(function(){var bs=[...document.querySelectorAll('.el-message-box__btns button')]; if(bs[0]) bs[0].click(); return 'cancel'})()`);
await sleep(500);
console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
