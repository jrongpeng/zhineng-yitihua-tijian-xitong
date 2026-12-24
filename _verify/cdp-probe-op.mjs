const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
console.log(tabs.map(t => ({ type: t.type, url: t.url.slice(0, 90) })));
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
if (!tab) process.exit(0);
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
console.log('URL:', await ev('location.href'));
console.log('TOKEN:', await ev(`(localStorage.getItem('hms_token')||'').slice(0,20)`));
console.log('BODY:', await ev('document.body.innerText.replace(/\\s+/g," ").slice(0,400)'));
ws.close(); process.exit(0);
