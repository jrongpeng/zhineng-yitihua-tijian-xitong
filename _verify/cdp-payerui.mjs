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
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 400) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
const S = `document.querySelector('.reg2').__vueParentComponent.setupState`;
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register?t=' + Date.now() }); await sleep(5000);
console.log('STATE0', await ev2(`(function(){const s=${S}; if(!s) return 'NO_STATE'; return JSON.stringify({step:s.step, hasUnit:s.hasUnit})})()`));

// 1) 进入第 2 步、挂单位、加两项，触发新版支付方弹窗
const unit = JSON.parse(fs.readFileSync('D:/DownLoad/hms-parent/_design/units.json', 'utf8'))[0];
await ev2(`(function(){const s=${S}; s.step=2; s.applyUnitPick(${JSON.stringify(unit)}); s.items.push(s.makeRow({name:'甲状腺彩超',deptName:'超声科',unitPrice:120,comboCode:'X1'})); return 'ok'})()`);
await sleep(600);
await ev2(`(function(){const s=${S}; s.itemKeyword='心电图'; window.__q='start'; s.quickAdd().then(function(v){window.__q='done:'+v}); return 'started'})()`);
await sleep(2600);
console.log('P box', await ev2(`(function(){const d=document.querySelector('.pc-dlg'); if(!d) return 'NO_DLG';
  const r=d.getBoundingClientRect(); return JSON.stringify({w:Math.round(r.width),h:Math.round(r.height),
   title:d.querySelector('h2')?.innerText, desc:d.querySelector('.pc-desc')?.innerText.replace(/\\s+/g,' '),
   chips:[...d.querySelectorAll('.pc-chip')].map(function(x){return x.innerText}),
   btns:[...d.querySelectorAll('button')].map(function(x){return x.innerText.replace(/\\s+/g,' ')})})})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-new-1.png');
// 选「个人支付」
await ev2(`(function(){const bs=[...document.querySelectorAll('.pc-choice')]; (bs[1]||bs[0]).click(); return 'click self'})()`);
await sleep(900);
console.log('P rows', await ev2(`(function(){const s=${S}; return JSON.stringify(s.items.map(function(r){return {n:r.name,pw:r.payWay,src:r.sourceType}}))})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-new-2.png');

// 2) 通用确认框（重置页面）看全局样式
await ev2(`(function(){const s=${S}; s.resetPage(); return 'open'})()`);
await sleep(1200);
console.log('MB', await ev2(`(function(){const b=document.querySelector('.el-message-box'); if(!b) return 'NO_BOX';
  const r=b.getBoundingClientRect(); const cs=getComputedStyle(b);
  return JSON.stringify({w:Math.round(r.width),h:Math.round(r.height),radius:cs.borderRadius,title:b.querySelector('.el-message-box__title')?.innerText,
   msg:b.querySelector('.el-message-box__message')?.innerText,
   statusShown:(function(){var x=b.querySelector('.el-message-box__status');return x?getComputedStyle(x).display:'none-el'},
   btns:[...b.querySelectorAll('.el-message-box__btns button')].map(function(x){var c=getComputedStyle(x);return {t:x.innerText.trim(),bg:c.backgroundColor,color:c.color,mr:c.marginRight}})})})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-new-3.png');
// 关掉
await ev2(`(function(){const bs=[...document.querySelectorAll('.el-message-box__btns button')]; if(bs[0]) bs[0].click(); return 'cancel'})()`);
await sleep(600);

// 3) 提示型 alert（只有确定按钮）
await ev2(`(function(){const s=${S}; return 'x'})()`);
await ev2(`import('/src/utils/print.js').catch(function(){})`);
await ev2(`(function(){window.__alertTest=1; return 'ok'})()`);
console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
