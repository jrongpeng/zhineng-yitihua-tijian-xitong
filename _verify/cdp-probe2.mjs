const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && t.url.includes('127.0.0.1:5173')) || tabs.find((t) => t.type === 'page' && !t.url.startsWith('file:'));
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 400) : ''));
console.log('URL', await ev2('location.href'));
console.log('URL2', await ev2('location.pathname'));
console.log('PROBE', await ev2(`(function(){const el=document.querySelector('.reg2'); if(!el) return 'no .reg2; body='+document.body.innerText.slice(0,120);
 const c=el.__vueParentComponent; if(!c) return 'no comp';
 const s=c.setupState||{};
 return {keys:Object.keys(s).length, hasTotals:typeof s.totals, totalsKind:(s.totals&&s.totals.value!==undefined)?'ref':'plain',
  stepType:typeof s.step, stepVal:(s.step&&s.step.value!==undefined)?s.step.value:s.step,
  items:Array.isArray(s.items)?s.items.length:((s.items&&s.items.value)?('ref '+s.items.value.length):'n/a')}})()`));
process.exit(0);
