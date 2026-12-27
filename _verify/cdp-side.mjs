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
console.log('SIDE', await ev2(`(function(){var a=document.querySelector('aside, .sidebar, .side'); return a? a.className: 'none'})()`));
console.log('HTMLSNIP', await ev2(`(function(){var a=document.querySelector('aside, .sidebar, .side'); if(!a) return 'none'; return a.innerHTML.slice(0,600).replace(/\\s+/g,' ')})()`));
console.log('MENUCLASSES', await ev2(`JSON.stringify([...new Set([...document.querySelectorAll('aside *')].map(x=>x.className).filter(c=>typeof c==='string'&&c))].slice(0,25))`));
process.exit(0);
