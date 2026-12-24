const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const urls=[];
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Network.requestWillBeSent' && m.params.request.url.includes('/reg/packages')) urls.push(decodeURIComponent(m.params.request.url.split('?')[1]||'')); };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable'); await send('Network.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
console.log('STEP:', await ev(`document.querySelector('.rail-step.on')?.innerText.replace(/\s+/g,' ')`));
console.log('FIELD:', await ev(`document.querySelector('.uc-box input')?.value + ' | contractId=' + (window.__v2?window.__v2.form.contractId:'?')`));
await ev(`(function(){var b=Array.from(document.querySelectorAll('button')).find(x=>x.innerText.includes('下一步：选套餐'));if(b)b.click();return 1})()`);
await sleep(2500);
console.log('PKGREQ:', JSON.stringify(urls));
console.log('ROWS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.candtable tbody tr')).slice(0,4).map(tr=>tr.innerText.replace(/\s+/g,' ').slice(0,52)))`));
console.log('TAGS:', await ev(`document.querySelectorAll('.unit-pkg-tag').length`));
process.exit(0);
