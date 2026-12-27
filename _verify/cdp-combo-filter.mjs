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
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 300) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
// 记录 /md/combo 请求 URL
const reqs = [];
ws.addEventListener('message', (ev) => { const m = JSON.parse(ev.data); if (m.method === 'Network.requestWillBeSent' && /md\/combo|combo\/page/.test(m.params.request.url)) reqs.push(m.params.request.url); });
// 写入列筛选记忆并打开页面
await ev2(`localStorage.setItem('hms_v2_filter_md-combo', JSON.stringify({execDeptName:'检验科'})); 1`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/#/md/combo' });
await sleep(6000);
console.log('REQS', JSON.stringify(reqs.slice(-4), null, 1));
console.log('CHIP', await ev2(`(function(){var a=document.querySelector('.active-filters'); return a? a.innerText.replace(/\\s+/g,' ').slice(0,120):'nochip'})()`));
console.log('DATA', await ev2(`(function(){var t=document.querySelector('.pro-table'); if(!t) return 'notable'; var trs=[...t.querySelectorAll('.el-table__body tbody tr')]; return JSON.stringify(trs.slice(0,12).map(function(tr){var tds=[...tr.querySelectorAll('td')]; return tds.map(function(d){return d.innerText.trim()}).filter(Boolean).slice(0,5).join(' | ')}))})()`));
console.log('PAGER', await ev2(`(function(){var p=document.querySelector('.el-pagination__total'); return p?p.innerText:'?'})()`));
await shot('D:/DownLoad/hms-parent/_design/md-combo-filter.png');
process.exit(0);
