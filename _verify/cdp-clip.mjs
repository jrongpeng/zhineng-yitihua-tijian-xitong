const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
console.log(await ev(`(function(){var i=document.querySelector('.uc-box input');if(!document.querySelector('.uc-panel')){i.dispatchEvent(new FocusEvent('focus'))}
 return 1})()`));
console.log(await ev(`(function(){var p=document.querySelector('.uc-panel');if(!p)return 'no panel';var r=p.getBoundingClientRect();var out=[];var el=p.parentElement;
 while(el&&el!==document.body){var cs=getComputedStyle(el);if(cs.overflow!=='visible'||cs.zIndex!=='auto')out.push(el.className.slice(0,28)+'|ov='+cs.overflow+'|z='+cs.zIndex+'|pos='+cs.position);el=el.parentElement}
 var card=document.querySelector('.pkgband')||null;return JSON.stringify({panel:[Math.round(r.y),Math.round(r.height)],clippers:out})})()`));
process.exit(0);
