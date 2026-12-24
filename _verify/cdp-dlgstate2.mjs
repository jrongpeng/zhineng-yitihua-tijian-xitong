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
console.log('OVERLAYS:', await ev(`document.querySelectorAll('.el-overlay').length`));
console.log('VISIBLE_DIALOGS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.el-dialog')).filter(d=>getComputedStyle(d.closest('.el-overlay')||d).display!=='none').map(d=>d.innerText.slice(0,20)))`));
console.log('BOXSTYLE:', await ev(`(function(){var d=document.querySelector('.unit-pick-dlg');var o=d.closest('.el-overlay');return JSON.stringify({innerDisp:getComputedStyle(d).display,ovDisp:getComputedStyle(o).display,ovStyleAttr:o.getAttribute('style'),dlgStyleAttr:d.getAttribute('style')})})()`));
process.exit(0);
