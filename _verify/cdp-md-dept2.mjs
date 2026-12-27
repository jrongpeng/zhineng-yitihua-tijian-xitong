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
ws.addEventListener('message', (ev) => { const m = JSON.parse(ev.data); if (m.method === 'Network.requestWillBeSent' && /md\/combo\/page/.test(m.params.request.url)) reqs.push(decodeURIComponent(m.params.request.url)); });
// 先清空筛选
console.log('CLEAR', await ev2(`(function(){var a=document.querySelector('.active-filters .el-button'); if(a){a.click(); return 'clicked'} return 'nochip'})()`));
await sleep(2500);
console.log('CHIPTAG', await ev2(`(function(){var t=document.querySelector('.active-filters .el-tag'); return t? t.outerHTML.slice(0,200):'none'})()`));
// 打开执行科室列头筛选 → 展开下拉 → 选检验科 → 筛选
console.log('OPEN', await ev2(`(function(){var ths=[...document.querySelectorAll('.md-page .el-table__header th')]; var th=ths.find(function(x){return x.innerText.indexOf('执行科室')>=0}); if(!th) return 'noth'; th.querySelector('.th-wrap').click(); return 'ok'})()`));
await sleep(700);
console.log('DROPDOWN', await ev2(`(function(){var s=document.querySelector('.column-filter .el-select'); if(!s) return 'nosel'; s.querySelector('.el-select__wrapper, .el-input__wrapper').click(); return 'ok'})()`));
await sleep(1200);
console.log('OPTIONS', await ev2(`(function(){var os=[...document.querySelectorAll('.el-select-dropdown__item')].map(function(x){return x.innerText.trim()}); return JSON.stringify(os.slice(0,8))})()`));
await shot('D:/DownLoad/hms-parent/_design/md-dept-filter-panel.png');
console.log('PICK', await ev2(`(function(){var it=[...document.querySelectorAll('.el-select-dropdown__item')].find(function(x){return x.innerText.trim()==='检验科'}); if(!it) return 'noitem'; it.click(); return 'ok'})()`));
await sleep(800);
console.log('APPLYBTN', await ev2(`(function(){var b=[...document.querySelectorAll('.column-filter .cf-foot button')]; var t=b.find(function(x){return x.innerText.trim()==='筛选'}); if(!t) return 'nobtn'; t.click(); return 'ok'})()`));
await sleep(3000);
console.log('REQS', JSON.stringify(reqs.slice(-2), null, 1));
console.log('PAGER', await ev2(`(function(){var p=document.querySelector('.el-pagination__total'); return p?p.innerText:'?'})()`));
console.log('CHIP', await ev2(`(function(){var a=document.querySelector('.active-filters'); return a? a.innerText.replace(/\\s+/g,' ').slice(0,90):'nochip'})()`));
console.log('TAGBOX', await ev2(`(function(){var t=document.querySelector('.active-filters .el-tag'); if(!t) return 'nonetag'; var r=t.getBoundingClientRect(); return JSON.stringify({w:Math.round(r.width),h:Math.round(r.height),txt:t.innerText})})()`));
await shot('D:/DownLoad/hms-parent/_design/md-dept-filter-result.png');
process.exit(0);
