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
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
console.log('CLOSE_BTN:', await ev(`(function(){var d=document.querySelector('.unit-pick-dlg');var b=Array.from(d.querySelectorAll('button')).find(x=>x.innerText.trim()==='关闭');if(!b)return 'none';b.click();return 'clicked'})()`));
await sleep(1200);
console.log('AFTER:', await ev(`(function(){var d=document.querySelector('.unit-pick-dlg');var o=d.closest('.el-overlay');return JSON.stringify({ov:getComputedStyle(o).display,ovStyle:o.getAttribute('style')})})()`));
process.exit(0);
