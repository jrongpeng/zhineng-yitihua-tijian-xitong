import fs from 'fs';
const PORT = 9333;
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
})).json();
const token = login?.data?.accessToken;
const refresh = login?.data?.refreshToken || '';
const userInfo = JSON.stringify(login?.data?.userInfo || {});
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1560, height: 940, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(userInfo)});'OK'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/system' });
await sleep(7000);
// 切到 V2.0 参数中心
await ev(`(function(){var t=Array.from(document.querySelectorAll('.el-tabs__item')).find(x=>x.innerText.indexOf('V2.0')>-1);if(t)t.click();return !!t})()`);
await sleep(1500);
// 滚到 print.printer.name 行
const info = await ev(`(function(){
  var rows=Array.from(document.querySelectorAll('.el-table__row'));
  var hit=rows.find(r=>r.innerText.indexOf('print.printer.name')>-1);
  if(!hit) return 'ROW_NOT_FOUND';
  hit.scrollIntoView({block:'center'});
  var inputs=hit.querySelectorAll('input'); var sel=hit.querySelectorAll('.el-select');
  return JSON.stringify({text:hit.innerText.replace(/\\s+/g,' '), hasSelect:sel.length>0, inputVal:inputs.length?inputs[0].value:''});
})()`);
console.log('PRINTER_ROW:', info);
await sleep(800);
await shot('D:/DownLoad/hms-parent/_verify/param-print-printer.png');
// 展开打印机下拉看选项
const opts = await ev(`(function(){
  var rows=Array.from(document.querySelectorAll('.el-table__row'));
  var hit=rows.find(r=>r.innerText.indexOf('print.printer.name')>-1); if(!hit) return 'NO_ROW';
  var sel=hit.querySelector('.el-select'); if(!sel) return 'NO_SELECT';
  sel.querySelector('.el-select__wrapper, .select-trigger, .el-input').click();
  return 'CLICKED';
})()`);
await sleep(900);
console.log('OPTS:', await ev(`Array.from(document.querySelectorAll('.el-select-dropdown__item')).map(x=>x.innerText.trim()).join(' | ')`));
await shot('D:/DownLoad/hms-parent/_verify/param-print-printer-options.png');
process.exit(0);
