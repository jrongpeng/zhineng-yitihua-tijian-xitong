import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

console.log('URL:', await ev('location.href'));
console.log('KEYS:', await ev('JSON.stringify(Object.keys(localStorage))'));
console.log('PROBE:', await ev(`(async()=>{try{const r=await fetch('/admin/v2/positive-notice/pending?limit=4',{headers:{Authorization:'Bearer '+(localStorage.getItem('hms_token')||localStorage.getItem('token')||'')}});return r.status+' '+ (await r.text()).slice(0,160);}catch(e){return 'FETCH_ERR '+e.message}})()`));
ws.close(); process.exit(0);
