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
await ev2(`localStorage.removeItem('hms_v2_filter_md-combo'); 1`);
console.log('PUSH', await ev2(`(function(){var r=document.querySelector('#app').__vue_app__.config.globalProperties.$router; r.push('/md/combo'); return 'ok'})()`));
await sleep(6500);
// 打开「执行科室」列头筛选面板
console.log('OPEN', await ev2(`(function(){var ths=[...document.querySelectorAll('.md-page .el-table__header th')]; var th=ths.find(function(x){return x.innerText.indexOf('执行科室')>=0}); if(!th) return 'noth'; var w=th.querySelector('.th-wrap'); w.click(); return 'ok'})()`));
await sleep(900);
console.log('PANEL', await ev2(`(function(){var p=document.querySelector('.column-filter'); if(!p) return 'nopanel'; return JSON.stringify({hasSelect: !!p.querySelector('.el-select'), text: p.innerText.replace(/\\s+/g,' ').slice(0,90)})})()`));
await ev2(`(function(){var s=document.querySelector('.column-filter .el-select'); if(s) s.querySelector('input').focus(); return 1})()`);
await sleep(1200);
await shot('D:/DownLoad/hms-parent/_design/md-dept-filter-panel.png');
// 选中「检验科」并筛选
console.log('APPLY', await ev2(`(async function(){
  var tb=document.querySelector('.pro-table'); var st=tb.__vueParentComponent.setupState;
  var panel=document.querySelector('.column-filter'); if(panel){var btns=panel.querySelectorAll('.cf-foot button'); if(btns[1]) btns[1].click();}
  return 'ok'})()`));
await sleep(500);
console.log('SET', await ev2(`(function(){var st=document.querySelector('.pro-table').__vueParentComponent.setupState; st.columnFilters.execDeptName='检验科'; st.query.execDeptName='检验科'; st.load(); return 'ok'})()`));
await sleep(3000);
console.log('REQS', JSON.stringify(reqs.slice(-2), null, 1));
console.log('DATA', await ev2(`(function(){var t=document.querySelector('.md-page'); var trs=[...t.querySelectorAll('.el-table__body tbody tr')]; return JSON.stringify(trs.slice(0,8).map(function(tr){var tds=[...tr.querySelectorAll('td')]; return tds.map(function(d){return d.innerText.trim()}).filter(Boolean).slice(1,6).join(' | ')}))})()`));
console.log('PAGER', await ev2(`(function(){var p=document.querySelector('.el-pagination__total'); return p?p.innerText:'?'})()`));
console.log('CHIP', await ev2(`(function(){var a=document.querySelector('.active-filters'); return a? a.innerText.replace(/\\s+/g,' ').slice(0,80):'nochip'})()`));
await shot('D:/DownLoad/hms-parent/_design/md-dept-filter-result.png');
process.exit(0);
