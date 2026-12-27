const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && t.url.includes('127.0.0.1:5173'));
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 300) : ''));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
console.log('SV', await ev2('window.__sv'));
console.log('BOX', await ev2(`(function(){const bs=[...document.querySelectorAll('.el-message-box')];const b=bs[bs.length-1];
 if(!b) return 'no box'; return JSON.stringify({t:b.querySelector('.el-message-box__title')?.innerText, m:b.querySelector('.el-message-box__message')?.innerText.slice(0,160), btns:[...b.querySelectorAll('button')].map(x=>x.innerText.trim())})})()`));
// 若有弹窗就点确认
console.log('CLICK', await ev2(`(function(){const bs=[...document.querySelectorAll('.el-message-box')];const b=bs[bs.length-1]; if(!b) return 'none';
 const x=[...b.querySelectorAll('.el-message-box__btns button')]; const hit=x[x.length-1]; if(hit) hit.click(); return JSON.stringify(x.map(e=>e.innerText.trim()))})()`));
await sleep(5000);
console.log('SV2', await ev2('window.__sv'));
console.log('BOX2', await ev2(`document.querySelectorAll('.el-message-box').length`));
process.exit(0);
