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
await send('Page.navigate', { url: BASE + '/onsite-register' }); await sleep(4200);
const state = () => ev2(`(function(){const s=${S}; return JSON.stringify({hasUnit:s.hasUnit,
  rows:(s.items||[]).map(r=>({n:r.name,pw:r.payWay,touched:!!r.payerTouched,src:r.sourceType})), totals:s.totals, cash:s.cashPaid})})()`);
const boxCount = () => ev2(`document.querySelectorAll('.el-message-box').length`);

// ===== A. 个人登记：quickAdd 不应弹窗 =====
await ev2(`(function(){const s=${S}; s.step=2; return 'go2'})()`);
await sleep(400);
await ev2(`(function(){const s=${S}; s.itemKeyword='血常规'; s.quickAdd(); return 'start'})()`);
await sleep(2500);
console.log('A boxes(应为0)=', await boxCount(), 'rows=', await state());
await shot('D:/DownLoad/hms-parent/_design/payer-5-person-add.png');
// 滚到明细表
await ev2(`(function(){const t=document.querySelector('.itemtable'); if(t) t.scrollIntoView({block:'center'}); return 'scroll'})()`);
await sleep(600);
console.log('A selects', JSON.stringify(await ev2(`[...document.querySelectorAll('.pay-sel')].map(e=>({v:e.value,dis:e.disabled,txt:e.options[e.selectedIndex].text}))`)));
await shot('D:/DownLoad/hms-parent/_design/payer-6-table-person.png');

// ===== B. 单位人员：quickAdd 应弹窗并能落成个人支付 =====
const unit = JSON.parse(fs.readFileSync('D:/DownLoad/hms-parent/_design/units.json', 'utf8'))[0];
await ev2(`(function(){const s=${S}; s.applyUnitPick(${JSON.stringify(unit)}); return 'picked'})()`);
await sleep(700);
await ev2(`(function(){const s=${S}; s.itemKeyword='血常规'; window.__q='started'; s.quickAdd().then(function(){window.__q='done'}); return 'started'})()`);
await sleep(2500);
console.log('B boxes(应为1)=', await boxCount(), await ev2(`(function(){const bs=[...document.querySelectorAll('.el-message-box')]; const b=bs[bs.length-1];
  const x=b?[...b.querySelectorAll('.el-message-box__btns button')]:[]; const hit=x.find(e=>e.innerText.includes('个人支付')); if(hit) hit.click(); return JSON.stringify(x.map(e=>e.innerText.trim()))})()`));
await sleep(1500);
console.log('B rows', await state(), 'q=', await ev2('window.__q'));
await ev2(`(function(){const t=document.querySelector('.itemtable'); if(t) t.scrollIntoView({block:'center'}); return 'scroll'})()`);
await sleep(600);
console.log('B selects', JSON.stringify(await ev2(`[...document.querySelectorAll('.pay-sel')].map(e=>({v:e.value,dis:e.disabled,txt:e.options[e.selectedIndex].text}))`)));
await shot('D:/DownLoad/hms-parent/_design/payer-7-table-unit.png');

// ===== C. 保存落库（校验 pay_way） =====
await ev2(`(function(){const s=${S};
  s.form.name='支付方测试'; s.form.idCardNo='340101199001011234'; s.form.sexFlag='1'; s.form.phone='13800001234';
  s.form.birthday='1990-01-01'; s.form.age=36; s.sitePhoto='data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8AAAwAB/AL+3Q0AAAAASUVORK5CYII=';
  return JSON.stringify({rows:s.items.length})})()`);
await sleep(300);
console.log('C save', await ev2(`(function(){const s=${S}; window.__sv='pending'; s.doSave(true).then(function(r){window.__sv=JSON.stringify(r)}).catch(function(e){window.__sv='ERR '+e.message}); return 'started'})()`));
await sleep(6000);
console.log('C result', await ev2('window.__sv'));
await shot('D:/DownLoad/hms-parent/_design/payer-8-saved.png');
console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
