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
console.log('URL:', await ev('location.href'));
console.log('BAR:', await ev(`(function(){var el=Array.from(document.querySelectorAll('*')).filter(function(n){return n.children.length===0 && n.innerText && n.innerText.trim()==='打印'})[0]; if(!el) return 'NO_PRINT_BTN'; var p=el, chain=[]; for(var i=0;i<5&&p;i++){ chain.push(p.tagName+'#'+(p.id||'')+'.'+((p.className&&p.className.toString())||'').replace(/\\s+/g,'.')); p=p.parentElement; } return chain.join(' < ');})()`));
ws.close(); process.exit(0);
