import fs from 'fs';
const PORT = Number(process.env.CDP_PORT || 9333);
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && t.url.includes('127.0.0.1:5173'))
  || tabs.find((t) => t.type === 'page' && !t.url.startsWith('file:') && !t.url.includes('doubao.link'))
  || tabs.find((t) => t.type === 'page');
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
const BASE = 'http://127.0.0.1:5173';
const S = `document.querySelector('.reg2').__vueParentComponent.setupState`;

await send('Page.navigate', { url: BASE + '/' }); await sleep(2500);
console.log('LOGIN', await ev2(`(async()=>{
  const r = await fetch('/admin/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({username:'admin',password:'123456'})}).then(x=>x.json());
  const d = r.data||r; const u = d.userInfo||{};
  if(!d.accessToken) return 'FAIL '+JSON.stringify(r).slice(0,180);
  localStorage.setItem('hms_token',d.accessToken);
  localStorage.setItem('hms_refresh_token',d.refreshToken||'');
  localStorage.setItem('hms_user',JSON.stringify(u));
  localStorage.setItem('hms_permissions',JSON.stringify(u.permissions||[]));
  return 'OK perms='+((u.permissions||[]).length);
})()`));

await send('Page.navigate', { url: BASE + '/onsite-register' }); await sleep(4500);
const state = () => ev2(`(function(){const s=${S}; if(!s) return 'NO_STATE'; return {step:s.step.value,hasUnit:s.hasUnit.value,
  rows:(s.items.value||[]).map(r=>({n:r.name,pw:r.payWay,touched:!!r.payerTouched,bill:r.billing,src:r.sourceType})),
  totals:JSON.parse(JSON.stringify(s.totals.value)),cash:s.cashPaid.value}})()`);
console.log('INIT', JSON.stringify(await state()));

// ===== 场景 1：个人登记（无单位），手工加一项 =====
await ev2(`(function(){const s=${S}; s.step.value=2;
  s.items.value=[s.makeRow({name:'血常规',deptName:'检验科',unitPrice:35,comboCode:'TEST001'}),
                 s.makeRow({name:'尿常规',deptName:'检验科',unitPrice:20,comboCode:'TEST002'})]; return 'ok'})()`);
await sleep(600);
console.log('P1 rows', JSON.stringify((await state()).rows));
console.log('P1 selects', JSON.stringify(await ev2(`[...document.querySelectorAll('.pay-sel')].map(e=>({v:e.value,dis:e.disabled,txt:e.options[e.selectedIndex].text}))`)));
await shot('D:/DownLoad/hms-parent/_design/payer-1-person.png');

// ===== 场景 2：选单位合同 → 自动转单位支付 =====
const unit = JSON.parse(fs.readFileSync('D:/DownLoad/hms-parent/_design/units.json', 'utf8'))[0];
console.log('UNIT', JSON.stringify(unit));
console.log('P2 pick', await ev2(`(function(){const s=${S};
  const row=${JSON.stringify(unit)};
  s.applyUnitPick(row); return JSON.stringify({hasUnit:s.hasUnit.value, unit:s.unitName.value, ct:s.form.contractCode})})()`));
await sleep(600);
console.log('P2 rows', JSON.stringify((await state()).rows));
console.log('P2 selects', JSON.stringify(await ev2(`[...document.querySelectorAll('.pay-sel')].map(e=>({v:e.value,dis:e.disabled,txt:e.options[e.selectedIndex].text}))`)));
await shot('D:/DownLoad/hms-parent/_design/payer-2-unit.png');

// ===== 场景 3：单位人员单独加项 → 弹「支付方确认」 =====
await ev2(`window.__payerP=(async()=>{const s=${S};
  return await s.askPayerFor([{name:'甲状腺彩超',amount:120},{name:'心电图',amount:30}],'单独新增')})()`);
await sleep(900);
console.log('P3 box', await ev2(`(function(){const b=document.querySelector('.el-message-box'); if(!b) return 'NO_BOX';
  return {title:b.querySelector('.el-message-box__title')?.innerText, msg:b.querySelector('.el-message-box__message')?.innerText,
          btns:[...b.querySelectorAll('.el-message-box__btns button')].map(x=>x.innerText.trim())}})()`));
await shot('D:/DownLoad/hms-parent/_design/payer-3-ask.png');
// 选「单位支付」
await ev2(`(function(){const b=document.querySelector('.el-message-box'); const bs=[...b.querySelectorAll('.el-message-box__btns button')];
  (bs.find(x=>x.innerText.includes('单位支付'))||bs[bs.length-1]).click(); return 'clicked'})()`);
await sleep(700);
console.log('P3 result', await ev2(`window.__payerP`));

// 再来一次，选「个人支付」
await ev2(`window.__payerP2=(async()=>{const s=${S}; return await s.askPayerFor([{name:'幽门螺杆菌吹气',amount:90}],'单独新增')})()`);
await sleep(900);
await ev2(`(function(){const b=document.querySelector('.el-message-box'); const bs=[...b.querySelectorAll('.el-message-box__btns button')];
  (bs.find(x=>x.innerText.includes('个人支付'))||bs[0]).click(); return 'clicked'})()`);
await sleep(700);
console.log('P3b result(个人支付)', await ev2(`window.__payerP2`));

// 真正走 quickAdd 表单流程（单位人员单加一项，默认弹窗 → 单位支付）
await ev2(`(async()=>{const s=${S}; s.itemKeyword.value='血'; const p=s.quickAdd(); await new Promise(r=>setTimeout(r,1200));
  const b=document.querySelector('.el-message-box'); if(b){const bs=[...b.querySelectorAll('.el-message-box__btns button')]; (bs.find(x=>x.innerText.includes('单位支付'))||bs[bs.length-1]).click();}
  await p; return 'done'})()`);
await sleep(1500);
console.log('P4 rows', JSON.stringify((await state()).rows));

// ===== 场景 4：结算页金额拆分 =====
await ev2(`(function(){const s=${S}; s.items.value.forEach(r=>{ if(r.sourceType!=='PKG') r.payWay='1'; });
  s.items.value[0].payWay='2'; s.items.value[0].payerTouched=true;
  s.feeReduce.value=0; s.cashPaid.value=0; s.step.value=3; return 'ok'})()`);
await sleep(500);
await ev2(`(function(){const s=${S}; if(s.chargeTogether.value && !Number(s.cashPaid.value)) s.cashPaid.value=s.totals.value.selfPay; return 'fill'})()`);
await sleep(500);
console.log('P5 state', JSON.stringify(await state()));
console.log('P5 feeRows', JSON.stringify(await ev2(`[...document.querySelectorAll('.feebox')].slice(0,2).map(b=>[...b.querySelectorAll('.frow')].map(r=>r.innerText.replace(/\\s+/g,' ').trim()))`)));
await shot('D:/DownLoad/hms-parent/_design/payer-4-settle.png');

console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
