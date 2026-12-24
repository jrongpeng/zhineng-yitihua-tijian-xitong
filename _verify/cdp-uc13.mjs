const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const reqs = new Map(); const resp=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Network.requestWillBeSent' && m.params.request.url.includes('/reg/units')) reqs.set(m.params.requestId, m.params.request.url);
  if (m.method === 'Network.responseReceived' && reqs.has(m.params.requestId)) resp.push(m.params.response.status + ' ' + m.params.response.url.split('/admin')[1]);
  if (m.method === 'Network.loadingFailed' && reqs.has(m.params.requestId)) resp.push('FAILED ' + reqs.get(m.params.requestId)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register' }); await sleep(9000);
await ev(`(function(){var f=document.querySelector('.fold');if(!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`); await sleep(1000);
await ev(`document.querySelector('.uc-box input').focus()`); await sleep(2500);
console.log('OPEN/ITEMS:', await ev(`document.querySelector('.uc-box').className + ' items=' + document.querySelectorAll('.uc-item').length`));
console.log('REQS:', JSON.stringify(resp));
process.exit(0);
