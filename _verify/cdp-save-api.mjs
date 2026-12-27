const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && t.url.includes('127.0.0.1:5173'));
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 400) : ''));
const S = `document.querySelector('.reg2').__vueParentComponent.setupState`;
// 关掉残留弹窗
await ev2(`(function(){document.querySelectorAll('.el-message-box__headerbtn').forEach(b=>b.click()); return 'x'})()`);
console.log('STATE', await ev2(`(function(){const s=${S}; return JSON.stringify({hasUnit:s.hasUnit, rows:s.items.map(r=>({n:r.name,pw:r.payWay,src:r.sourceType})), totals:s.totals, ct:s.form.contractCode})})()`));
console.log('SAVE', await ev2(`(async function(){const s=${S};
  s.form.name='支付方测试甲'; s.form.idCardNo='340101199002021236'; s.form.sexFlag='1'; s.form.phone='13800009876';
  s.form.birthday='1990-02-02'; s.form.age=36; s.form.registerDate=s.form.registerDate||'2026-12-24';
  const p=s.buildPayload();
  const r=await fetch('/admin/v2/reg/save',{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+localStorage.getItem('hms_token')},body:JSON.stringify(p)}).then(x=>x.json());
  return JSON.stringify({peNo:r.data&&r.data.peNo, code:r.code, msg:r.message, items:p.items.map(function(i){return {n:i.name,pw:i.payWay,fp:i.finalPrice}}), recv:p.order.totalReceivable})})()`));
process.exit(0);
