import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const logs=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.consoleAPICalled') logs.push((m.params.args||[]).map(a=>a.value||a.description||'').join(' ').slice(0,160));
  if (m.method === 'Runtime.exceptionThrown') logs.push('EX:'+(m.params.exceptionDetails.exception?.description||'').slice(0,200)); };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
await send('Page.navigate', { url: 'http://127.0.0.1:5173/onsite-register' }); await sleep(9000);
console.log('BOX:', await ev(`!!document.querySelector('.uc-box')`));
await ev(`(function(){var f=document.querySelector('.fold');if(f&&!f.classList.contains('open'))f.querySelector('.fold-hd').click();return 1})()`); await sleep(800);
console.log('BOX2:', await ev(`!!document.querySelector('.uc-box')`));
await ev(`(function(){var i=document.querySelector('.uc-box input');if(i){i.focus();i.dispatchEvent(new Event('focus'));return 'focused'}return 'no-input'})()`);
await sleep(2000);
console.log('CLS:', await ev(`document.querySelector('.uc-box')?.className`));
console.log('PANEL:', await ev(`!!document.querySelector('.uc-panel')`));
console.log('LOGS:', JSON.stringify(logs.slice(-6)));
process.exit(0);
