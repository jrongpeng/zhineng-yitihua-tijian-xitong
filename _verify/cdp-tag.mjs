const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? '');
console.log(await ev2(`(function(){
  var t=document.querySelector('.active-filters .el-tag'); if(!t) return 'none';
  var cs=getComputedStyle(t);
  var kids=[...t.childNodes].map(function(n){return n.nodeType===3? 'TEXT:'+n.textContent.slice(0,20)+' w='+(n.parentNode.getBoundingClientRect().width):n.nodeName+'.'+n.className});
  return JSON.stringify({display:cs.display, width:cs.width, overflow:cs.overflow, position:cs.position, maxWidth:cs.maxWidth, flex:cs.flex, whiteSpace:cs.whiteSpace, fontSize:cs.fontSize, color:cs.color, kids:kids, html:t.outerHTML.slice(0,300)})
})()`));
process.exit(0);
