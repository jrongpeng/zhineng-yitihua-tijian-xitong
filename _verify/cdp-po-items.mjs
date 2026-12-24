import fs from 'fs';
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
console.log(await ev(`(function(){
  var poppers=Array.from(document.querySelectorAll('.unit-pick-po'));
  return JSON.stringify(poppers.map(function(p){
    var items=Array.from(p.querySelectorAll('.el-select-dropdown__item'));
    return {cls:p.className, html:p.innerHTML.length, items:items.length,
      itemRects:items.slice(0,2).map(function(i){var r=i.getBoundingClientRect();return [Math.round(r.x),Math.round(r.y),Math.round(r.width),Math.round(r.height)]}),
      display:getComputedStyle(p).display, transform:getComputedStyle(p).transform, op:getComputedStyle(p).opacity,
      listH: p.querySelector('.el-virtual-list')?Math.round(p.querySelector('.el-virtual-list').getBoundingClientRect().height):null};
  }));
})()`));
process.exit(0);
