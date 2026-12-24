const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const resp=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Network.responseReceived' && m.params.response.url.includes('/reg/units')) resp.push(m.params.response.status); };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable'); await send('Network.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true, includeCommandLineAPI: true }).then((r) => r.result.value ?? r.result.description);
await ev(`document.querySelector('.uc-box input').dispatchEvent(new FocusEvent('focus'))`);
console.log('T0:', await ev(`document.querySelector('.uc-box').className`));
await sleep(1500);
console.log('T1500:', await ev(`document.querySelector('.uc-box').className + ' items=' + document.querySelectorAll('.uc-item').length`));
console.log('RESP:', JSON.stringify(resp));
process.exit(0);
