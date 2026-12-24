const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await send('Page.navigate', { url: 'http://127.0.0.1:5173/dashboard#/md/operator' });
await sleep(5000);
console.log('URL:', await ev('location.href'));
console.log('TEXT:', await ev('document.body.innerText.replace(/\\s+/g," ").slice(-600)'));
console.log('TABLES:', await ev('document.querySelectorAll("table").length + " / rows=" + document.querySelectorAll("tbody tr").length'));
console.log('H3:', await ev('JSON.stringify(Array.from(document.querySelectorAll("h3")).map(h=>h.innerText))'));
ws.close(); process.exit(0);
