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
if (!tab) { console.log('NO_5173_TAB'); process.exit(1); }
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
const consoleErrors = []; const netHits = [];
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); }
  if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') consoleErrors.push(m.params.args.map(a => a.value ?? a.description ?? '').join(' ').slice(0, 160));
  if (m.method === 'Runtime.exceptionThrown') consoleErrors.push('EXC ' + (m.params.exceptionDetails.exception?.description || '').slice(0, 200));
  if (m.method === 'Network.responseReceived' && /admin\/v2\//.test(m.params.response.url)) netHits.push(m.params.response.status + ' ' + m.params.response.url.split('/admin/v2/')[1].split('?')[0]);
};
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1560, height: 940, deviceScaleFactor: 1, mobile: false });
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) { const { data } = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(data, 'base64')); }
async function setParam(v) {
  return ev(`fetch('/admin/v2/param/save',{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+(localStorage.getItem('hms_token')||'')},body:JSON.stringify({key:'print.guide.engine',value:'${v}'})}).then(r=>r.json()).then(j=>j.code)`);
}
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(userInfo)});'OK'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/inspect-1' });
await sleep(9000);
await ev(`(function(){var cb=document.querySelector('tr.main-row td.c-idx input[type=checkbox]');if(cb&&!cb.checked)cb.click();return true})()`);
await sleep(800);
console.log('SELECTED:', await ev(`document.querySelectorAll('tr.main-row td.c-idx input[type=checkbox]:checked').length`));

async function runEngine(v) {
  await setParam(v);
  await sleep(400);
  await ev(`window.__hmsPrintLog=[];document.querySelectorAll('.el-message').forEach(n=>n.remove())`);
  netHits.length = 0;
  const clickAt = Date.now();
  await ev(`document.querySelector('.print-wrap .rb').click()`);
  const toasts = []; const logs = [];
  for (let i = 0; i < 12; i++) {
    await sleep(700);
    const t = await ev(`Array.from(document.querySelectorAll('.el-message')).map(n=>n.innerText.trim()).join(' | ')`);
    if (t && !toasts.includes(t)) toasts.push(t);
    const l = await ev(`JSON.stringify(window.__hmsPrintLog||[])`);
    if (l !== '[]' && !logs.includes(l)) logs.push(l);
  }
  const frames = await ev(`Array.from(document.querySelectorAll('iframe')).filter(f=>(f.src||'').indexOf('jmreport')>-1).map(f=>f.src).slice(-2)`);
  await shot(`D:/DownLoad/hms-parent/_verify/inspect1-print-${v.toLowerCase()}.png`);
  return { engine: v, ms: Date.now() - clickAt, toasts, logs, frames, net: netHits.slice(-6) };
}
for (const v of ['JIMU', 'ITEXT', 'HTML']) {
  const r = await runEngine(v);
  console.log('==', v, JSON.stringify(r));
  // 关掉可能弹出的浏览器打印窗口不影响无头
  await ev(`document.querySelectorAll('iframe[aria-hidden]').forEach(f=>f.remove())`);
}
await setParam('JIMU');
console.log('RESTORE:', await ev(`fetch('/admin/v2/print/guide-engine').then(r=>r.json()).then(j=>j.data.engine)`));
console.log('CONSOLE_ERRORS:', JSON.stringify(consoleErrors.slice(-6)));
process.exit(0);
