const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
console.log('COUNT:', await ev(`document.querySelectorAll('.uc-box').length`));
console.log('ALL:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.uc-box')).map(b=>{var r=b.getBoundingClientRect();return {cls:b.className, w:Math.round(r.width), h:Math.round(r.height), open:b.classList.contains('open')}}))`));
console.log('HTML:', await ev(`document.querySelector('.uc-box').outerHTML.slice(0,320)`));
process.exit(0);
