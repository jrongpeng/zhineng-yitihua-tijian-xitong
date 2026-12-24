const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true, includeCommandLineAPI: true }).then((r) => r.result.value ?? r.result.description);
console.log('LISTENERS:', await ev(`(function(){var i=document.querySelector('.uc-box input');var l=getEventListeners(i);return JSON.stringify(Object.keys(l).map(k=>k+':'+l[k].length))})()`));
console.log('COMP:', await ev(`(function(){var i=document.querySelector('.uc-box input');var c=i.__vueParentComponent||i.parentElement.__vueParentComponent;return c? c.type.__name || c.type.name || String(c.type) : 'none'})()`));
console.log('URL:', await ev(`location.href`));
process.exit(0);
