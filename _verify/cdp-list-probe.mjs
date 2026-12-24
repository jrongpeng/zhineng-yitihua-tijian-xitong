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
console.log('TOKEN:', await ev(`(localStorage.getItem('hms_token')||'NONE').slice(0,12)`));
console.log('VISIT_LIST:', await ev(`fetch('/admin/v2/visit/list?limit=5',{headers:{'Authorization':'Bearer '+(localStorage.getItem('hms_token')||'')}}).then(r=>r.text()).then(t=>t.slice(0,300))`));
console.log('EMPTY:', await ev(`(document.querySelector('.el-table__empty-text')||{}).innerText || ''`));
await sleep(3000);
console.log('ROWS2:', await ev(`document.querySelectorAll('.el-table__body-wrapper tbody tr').length`));
console.log('CARDS:', await ev(`document.querySelector('.reg-main') ? document.querySelector('.reg-main').innerText.replace(/\\s+/g,' ').slice(0,300) : 'NO_MAIN'`));
ws.close(); process.exit(0);
