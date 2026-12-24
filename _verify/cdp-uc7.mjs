import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const logs=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.consoleAPICalled' && (m.params.type==='error'||m.params.type==='warning')) logs.push(m.params.args.map(a=>a.value||a.description||'').join(' ').slice(0,300)); };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
console.log('ACTIVE:', await ev(`document.activeElement?.tagName + '/' + document.activeElement?.className`));
await ev(`document.querySelector('.uc-box input').dispatchEvent(new FocusEvent('focus'))`);
await sleep(60);
console.log('T60:', await ev(`document.querySelector('.uc-box').className + ' items=' + document.querySelectorAll('.uc-item').length`));
await sleep(400);
console.log('T460:', await ev(`document.querySelector('.uc-box').className + ' items=' + document.querySelectorAll('.uc-item').length`));
await sleep(1500);
console.log('T2000:', await ev(`document.querySelector('.uc-box').className + ' items=' + document.querySelectorAll('.uc-item').length`));
console.log('LOGS:', JSON.stringify(logs.slice(-5)));
process.exit(0);
