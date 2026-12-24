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
await ev(`document.querySelector('.unit-field .unit-select .el-select__wrapper').click()`); await sleep(1200);
console.log(await ev(`(function(){
  var p=document.querySelector('.unit-pick-po');
  if(!p) return 'no-po';
  var cs=getComputedStyle(p), r=p.getBoundingClientRect();
  var dd=p.querySelector('.el-select-dropdown'), dl=p.querySelector('.el-select-dropdown__list'), wr=p.querySelector('.el-select-dropdown__wrap');
  function info(el){ if(!el) return null; var c=getComputedStyle(el); var b=el.getBoundingClientRect(); return {cls:el.className,bg:c.backgroundColor,h:Math.round(b.height),w:Math.round(b.width),pos:c.position,ovf:c.overflow,z:c.zIndex,sh:c.boxShadow.slice(0,30)}; }
  return JSON.stringify({po:{cls:p.className,bg:cs.backgroundColor,h:Math.round(r.height),pos:cs.position,z:cs.zIndex,ovf:cs.overflow},dd:info(dd),dl:info(dl),wr:info(wr)});
})()`));
process.exit(0);
