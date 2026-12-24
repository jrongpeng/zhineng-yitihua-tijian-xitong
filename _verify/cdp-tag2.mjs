const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true }).then((r) => r.result.value ?? r.result.description);
console.log(await ev(`(function(){var t=document.querySelector('.unit-pick-table .el-tag');var cs=getComputedStyle(t);var r=t.getBoundingClientRect();var p=t.parentElement.getBoundingClientRect();return JSON.stringify({rect:[r.x|0,r.y|0,r.width|0,r.height|0],parent:[p.x|0,p.y|0,p.width|0,p.height|0],color:cs.color,bg:cs.backgroundColor,bd:cs.border,op:cs.opacity,vis:cs.visibility,disp:cs.display,cls:t.className})})()`));
process.exit(0);
