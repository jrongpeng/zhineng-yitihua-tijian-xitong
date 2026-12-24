import fs from 'fs';
const PORT = 9333;
const tabs0 = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs0.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
console.log('STATE:', await ev(`(function(){var f=document.querySelector('.pvd-frame');if(!f)return 'NO_FRAME';var d=f.contentDocument;return JSON.stringify({src:f.src,ready:d?d.readyState:'no-doc',len:d&&d.documentElement?d.documentElement.outerHTML.length:-1,head:d?d.head.innerHTML.slice(0,200):''});})()`));
// 再等 20s
await sleep(20000);
console.log('STATE2:', await ev(`(function(){var f=document.querySelector('.pvd-frame');if(!f)return 'NO_FRAME';var d=f.contentDocument;return JSON.stringify({ready:d?d.readyState:'no-doc',len:d&&d.documentElement?d.documentElement.outerHTML.length:-1,text:d&&d.body?d.body.innerText.replace(/\\s+/g,' ').slice(0,120):''});})()`));
// 直接在页面里另建 iframe 对照
console.log('DIRECT:', await ev(`(async function(){var f=document.createElement('iframe');f.style.cssText='position:fixed;left:-2000px;width:1100px;height:1300px';f.src='/jmreport/view/hms-guide-slip-000000000000001?visitNo=TJ202612210001';document.body.appendChild(f);await new Promise(r=>setTimeout(r,15000));var t='';try{t=f.contentDocument.body.innerText.replace(/\\s+/g,' ').slice(0,120)}catch(e){t='ERR'}f.remove();return t;})()`));
process.exit(0);
