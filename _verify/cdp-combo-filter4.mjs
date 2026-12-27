import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 400) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
const reqs = [];
ws.addEventListener('message', (ev) => { const m = JSON.parse(ev.data); if (m.method === 'Network.requestWillBeSent') { const u = m.params.request.url; if (/admin\/v2\/md/.test(u)) reqs.push(u); } });
// 展开「主数据管理」并点「主数据·组合项目」
console.log('CLICK', await ev2(`(function(){
  var groups=[...document.querySelectorAll('.el-menu-item, .menu-item, li, div')];
  var g=groups.find(function(x){return x.innerText.trim()==='主数据管理' && x.closest('.el-menu, .side-menu, aside')});
  if(g) g.click();
  return g? 'group':'nogroup'})()`));
await sleep(800);
console.log('CLICK2', await ev2(`(function(){
  var all=[...document.querySelectorAll('*')];
  var it=all.filter(function(x){return x.children.length===0 && x.innerText.trim()==='主数据·组合项目'})[0];
  if(it) it.click();
  return it? 'item':'noitem'})()`));
await sleep(6000);
console.log('REQS', JSON.stringify(reqs.slice(-4), null, 1));
console.log('CHIP', await ev2(`(function(){var a=document.querySelector('.active-filters'); return a? a.innerText.replace(/\\s+/g,' ').slice(0,140):'nochip'})()`));
console.log('DATA', await ev2(`(function(){var t=document.querySelector('.md-page'); if(!t) return 'nopage'; var trs=[...t.querySelectorAll('.el-table__body tbody tr')]; return JSON.stringify(trs.slice(0,10).map(function(tr){var tds=[...tr.querySelectorAll('td')]; return tds.map(function(d){return d.innerText.trim()}).filter(Boolean).slice(0,4).join(' | ')}))})()`));
console.log('PAGER', await ev2(`(function(){var p=document.querySelector('.el-pagination__total'); return p?p.innerText:'?'})()`));
await shot('D:/DownLoad/hms-parent/_design/md-combo-filter.png');
process.exit(0);
