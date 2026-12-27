import fs from 'fs';
const PORT = Number(process.env.CDP_PORT || 9333);
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && !t.url.startsWith('file:') && !t.url.includes('doubao.link'))
  || tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const errs = [];
ws.addEventListener('message', (ev) => { const m = JSON.parse(ev.data); if (m.method === 'Runtime.exceptionThrown') errs.push(m.params.exceptionDetails.text + ' ' + (m.params.exceptionDetails.exception?.description || '')); });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });

const BASE = 'http://127.0.0.1:5173';
await send('Page.navigate', { url: BASE + '/' }); await sleep(2500);
// 登录态注入
const login = await ev2(`(async()=>{
  const r = await fetch('/admin/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({username:'admin',password:'123456'})}).then(x=>x.json());
  const d = r.data||r; if(!d.accessToken) return 'LOGIN_FAIL '+JSON.stringify(r).slice(0,200);
  localStorage.setItem('hms_token',d.accessToken);
  localStorage.setItem('hms_refresh_token',d.refreshToken||'');
  localStorage.setItem('hms_user',JSON.stringify(d.user||{username:'admin',name:'admin'}));
  const p = d.permissions||d.perms||[];
  localStorage.setItem('hms_permissions',JSON.stringify(p));
  return 'OK perms='+(Array.isArray(p)?p.length:0);
})()`);
console.log('LOGIN', login);

await send('Page.navigate', { url: BASE + '/onsite-register' }); await sleep(4000);
// 状态探测
const st = () => ev2(`(function(){const el=document.querySelector('.reg2');const c=el&&el.__vueParentComponent;const s=c&&(c.setupState||c.ctx);if(!s)return 'NO_STATE';return {step:s.step&&s.step.value,hasUnit:s.hasUnit&&s.hasUnit.value,items:(s.items&&s.items.value||[]).map(function(r){return {n:r.name,pw:r.payWay,t:!!r.payerTouched,b:r.billing,src:r.sourceType}}),totals:s.totals&&JSON.parse(JSON.stringify(s.totals.value)),cash:s.cashPaid&&s.cashPaid.value,fmt:s.form&&s.form.contractCode}})()`);
console.log('INIT', JSON.stringify(await st()));

// ---- 场景1：个人登记，手工加一个项目 → 应默认「个人支付」且下拉禁用
await ev2(`(function(){const el=document.querySelector('.reg2');const s=el.__vueParentComponent.setupState;s.step.value=2;return 'ok'})()`);
await sleep(400);
await ev2(`(function(){const el=document.querySelector('.reg2');const s=el.__vueParentComponent.setupState;
  s.items.value.push(s.makeRow({name:'血常规（个人）',deptName:'检验科',unitPrice:35,comboCode:'TEST001'}));return 'pushed'})()`);
await sleep(500);
console.log('PERSON', JSON.stringify(await st()));
const dis = await ev2(`[...document.querySelectorAll('.pay-sel')].map(function(e){return {v:e.value,dis:e.disabled}}) .slice(0,3)`);
console.log('PERSON_SELECT', JSON.stringify(dis));
await shot('D:/DownLoad/hms-parent/_design/payer-1-person.png');

// ---- 场景2：选单位合同 → 已有项目自动转单位支付
const units = await ev2(`(async()=>{const r=await fetch('/admin/v2/reg/units?current=1&size=5',{headers:{Authorization:'Bearer '+localStorage.getItem('hms_token')}}).then(x=>x.json());const arr=(r.data&&(r.data.records||r.data))||[];return arr.map(function(u){return {contractId:u.contractId,contractName:u.contractName,unitCode:u.unitCode,contractCode:u.contractCode,unitName:u.unitName}})})()`);
console.log('UNITS', JSON.stringify(units).slice(0, 400));
fs.writeFileSync('D:/DownLoad/hms-parent/_design/units.json', JSON.stringify(units, null, 2));
await ev2(`(function(){const el=document.querySelector('.reg2');const s=el.__vueParentComponent.setupState;
  var u=(window.__u||null); return 'noop'})()`);
console.log('SCENE2_READY');
console.log('ERRORS:', errs.length ? errs.join(' | ') : 'none');
process.exit(0);
