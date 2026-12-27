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
const BASE = 'http://127.0.0.1:5173';
const S = `document.querySelector('.reg2').__vueParentComponent.setupState`;
await send('Page.navigate', { url: BASE + '/onsite-register' }); await sleep(4000);

const state = () => ev2(`(function(){const s=${S}; return JSON.stringify({step:s.step, hasUnit:s.hasUnit,
  rows:(s.items||[]).map(r=>({n:r.name,pw:r.payWay,touched:!!r.payerTouched,bill:r.billing,src:r.sourceType})),
  totals:s.totals, cash:s.cashPaid, feeReduce:s.feeReduce, contract:s.form.contractCode, unit:s.unitName})})()`);
const selects = () => ev2(`[...document.querySelectorAll('.pay-sel')].map(e=>({v:e.value,dis:e.disabled,txt:e.options[e.selectedIndex].text}))`);

console.log('INIT', await state());

// 场景1：个人登记加两项
await ev2(`(function(){const s=${S}; s.step=2;
  s.items.push(s.makeRow({name:'血常规',deptName:'检验科',unitPrice:35,comboCode:'TEST001'}));
  s.items.push(s.makeRow({name:'尿常规',deptName:'检验科',unitPrice:20,comboCode:'TEST002'})); return 'ok'})()`);
await sleep(700);
console.log('P1', await state());
console.log('P1 sel', JSON.stringify(await selects()));
await shot('D:/DownLoad/hms-parent/_design/payer-1-person.png');

// 场景2：选单位合同（真实 applyUnitPick）
const unit = JSON.parse(fs.readFileSync('D:/DownLoad/hms-parent/_design/units.json', 'utf8'))[0];
console.log('P2 pick', await ev2(`(function(){const s=${S}; s.applyUnitPick(${JSON.stringify(unit)});
  return JSON.stringify({hasUnit:s.hasUnit, unit:s.unitName, ct:s.form.contractCode})})()`));
await sleep(700);
console.log('P2', await state());
console.log('P2 sel', JSON.stringify(await selects()));
await shot('D:/DownLoad/hms-parent/_design/payer-2-unit.png');

// 场景3：单位人员单独加项 → 提醒弹窗（不 await，结果写 window.__r 轮询）
await ev2(`(function(){const s=${S}; window.__r='pending'; s.askPayerFor([{name:'甲状腺彩超',amount:120},{name:'心电图',amount:30}],'单独新增').then(function(v){window.__r=v}); return 'started'})()`);
await sleep(1000);
console.log('P3 box', await ev2(`(function(){const b=document.querySelector('.el-message-box'); if(!b) return 'NO_BOX';
  return JSON.stringify({title:b.querySelector('.el-message-box__title')?.innerText,
   msg:b.querySelector('.el-message-box__message')?.innerText,
   btns:[...b.querySelectorAll('.el-message-box__btns button')].map(x=>x.innerText.trim())})})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-3-ask.png');
await ev2(`(function(){const b=document.querySelector('.el-message-box'); const bs=[...b.querySelectorAll('.el-message-box__btns button')];
  (bs.find(x=>x.innerText.includes('单位支付'))||bs[bs.length-1]).click(); return 'click'})()`);
await sleep(800);
console.log('P3 单位支付 =>', await ev2('window.__r'));

await ev2(`(function(){const s=${S}; window.__r2='pending'; s.askPayerFor([{name:'幽门螺杆菌吹气',amount:90}],'单独新增').then(function(v){window.__r2=v}); return 'started'})()`);
await sleep(1200);
console.log('P3b boxes', await ev2(`(function(){const bs=[...document.querySelectorAll('.el-message-box')]; const b=bs[bs.length-1]||document;
  const x=[...(b.querySelectorAll?b.querySelectorAll('.el-message-box__btns button'):[])]; const hit=x.find(e=>e.innerText.includes('个人支付'))||x[0];
  if(hit) hit.click(); return JSON.stringify(x.map(e=>e.innerText.trim()))})()`));
await sleep(900);
console.log('P3 个人支付 =>', await ev2('window.__r2'));

// 走真实 quickAdd：单位人员加"血"→ 弹窗选单位支付
console.log('P4 quickAdd', await ev2(`(function(){const s=${S}; s.itemKeyword='血'; s.quickAdd(); return 'started'})()`));
await sleep(2000);
console.log('P4 boxes', await ev2(`(function(){const bs=[...document.querySelectorAll('.el-message-box')]; const b=bs[bs.length-1];
  const x=b?[...b.querySelectorAll('.el-message-box__btns button')]:[]; const hit=x.find(e=>e.innerText.includes('单位支付'))||x[x.length-1];
  if(hit) hit.click(); return JSON.stringify(x.map(e=>e.innerText.trim()))})()`));
await sleep(1500);
console.log('P4', await state());

// 场景4：结算页拆分（一项个人支付，其余单位支付）
await ev2(`(function(){const s=${S};
  s.items.forEach(function(r,i){ r.payWay = i===0 ? '2' : '1'; r.payerTouched = i===0; });
  s.feeReduce=0; s.cashPaid=0; s.step=3; return 'ok'})()`);
await sleep(500);
await ev2(`(function(){const s=${S}; if(s.chargeTogether && !Number(s.cashPaid)) s.cashPaid=s.totals.selfPay; return 'fill'})()`);
await sleep(600);
console.log('P5', await state());
console.log('P5 fee', JSON.stringify(await ev2(`[...document.querySelectorAll('.feebox')].slice(0,2).map(b=>[...b.querySelectorAll('.frow')].map(r=>r.innerText.replace(/\\s+/g,' ').trim()))`)));
console.log('P5 bar', await ev2(`document.querySelector('footer.bar').innerText.replace(/\\s+/g,' ')`));
await shot('D:/DownLoad/hms-parent/_design/payer-4-settle.png');
console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
