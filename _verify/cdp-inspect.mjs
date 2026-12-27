const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? '');
console.log('HASH', await ev2('location.href'));
console.log('WRAP', await ev2(`(function(){var a=document.querySelector('.app-main, .layout-main, main'); return a? a.className+' :: '+a.innerText.replace(/\\s+/g,' ').slice(0,200):'no main'})()`));
console.log('TABS', await ev2(`(function(){var t=[...document.querySelectorAll('.tabs-item, .page-tab')].map(function(x){return x.innerText.trim()}); return JSON.stringify(t)})()`));
console.log('PERMS', await ev2(`String(localStorage.getItem('hms_permissions')||'').slice(0,300)`));
process.exit(0);
