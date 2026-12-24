import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,200)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register' }); await sleep(10000);
await ev(`(function(){var f=document.querySelector('.fold');if(!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`); await sleep(900);
await ev(`document.querySelector('.uc-box input').focus()`); await sleep(2000);
console.log('ITEMS:', await ev(`document.querySelectorAll('.uc-item').length`));
console.log('API:', await ev(`(async function(){var r=await fetch('/admin/v2/reg/units?includeHidden=false',{headers:{Authorization:'Bearer '+localStorage.getItem('hms_token')}});var j=await r.json();return JSON.stringify({status:r.status,n:(j.data||[]).length,first:(j.data||[])[0]?.contractCode})})()`));
console.log('ERRS:', JSON.stringify(errs.slice(-3)));
process.exit(0);
