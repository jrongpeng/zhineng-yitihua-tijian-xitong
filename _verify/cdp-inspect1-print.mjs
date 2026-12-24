import fs from 'fs';
const PORT = 9333;
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
})).json();
const token = login?.data?.accessToken;
const refresh = login?.data?.refreshToken || '';
const userInfo = JSON.stringify(login?.data?.userInfo || {});
console.log('TOKEN_LEN:', (token || '').length);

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
  if (m.method === 'Runtime.exceptionThrown') consoleErrors.push('EXC ' + (m.params.exceptionDetails.exception?.description || '').slice(0, 160));
  if (m.method === 'Network.responseReceived' && /pdf-template\/render|jmreport\/view/.test(m.params.response.url)) netHits.push(m.params.response.status + ' ' + m.params.response.url.split('/').slice(3).join('/').slice(0, 90));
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
const toastText = () => ev(`(function(){var el=document.querySelectorAll('.el-message');return el.length?el[el.length-1].innerText.trim():'';})()`);

await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2200);
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(userInfo)});'OK'`);

async function openInspect1() {
  await send('Page.navigate', { url: 'http://127.0.0.1:5173/inspect-1' });
  await sleep(9000);
  const rows = await ev(`document.querySelectorAll('tr.main-row').length`);
  await ev(`(function(){var cb=document.querySelector('tr.main-row td.c-idx input[type=checkbox]');if(cb&&!cb.checked)cb.click();return !!cb;})()`);
  await sleep(900);
  const picked = await ev(`document.querySelectorAll('tr.main-row td.c-idx input[type=checkbox]:checked').length`);
  const label = await ev(`(document.querySelector('.print-wrap .rb')||{}).innerText`);
  return { rows, picked, railBtn: (label || '').trim() };
}
const out = {};
out.page = await openInspect1();
console.log('PAGE:', JSON.stringify(out.page));

// 打开打印内容下拉
await ev(`document.querySelector('.pw-arrow').click()`);
await sleep(800);
out.panel = await ev(`(function(){var p=document.querySelector('.pp-mode');var f=document.querySelector('.pp-f');return {mode:p?p.innerText.trim():'',footer:f?f.innerText.replace(/\\s+/g,' '):'',checked:Array.from(document.querySelectorAll('.pp-item.on')).map(x=>x.innerText.trim())};})()`);
console.log('PANEL:', JSON.stringify(out.panel));
await shot('D:/DownLoad/hms-parent/_verify/inspect1-print-panel.png');

// 点「预览」→ 等多单据
await ev(`(function(){var b=Array.from(document.querySelectorAll('.pp-f button')).find(x=>x.innerText.trim()==='预览');if(b)b.click();})()`);
await sleep(14000);
out.preview = await ev(`(function(){var d=document.querySelector('.pvd');if(!d)return {open:false};var f=document.querySelector('.pvd-frame');return {open:true,head:d.querySelector('.pvd-h').innerText.replace(/\\s+/g,' '),meta:d.querySelector('.pvd-meta').innerText.replace(/\\s+/g,' '),tabs:Array.from(document.querySelectorAll('.pvd-tab')).map(x=>x.innerText.trim()),active:(document.querySelector('.pvd-tab.on')||{}).innerText,src:(f&&f.src)||'',hasSrcdoc:!!(f&&f.getAttribute('srcdoc')),frameText:(function(){try{var t=f.contentDocument.body.innerText.replace(/\\s+/g,' ');return t.slice(0,180)}catch(e){return 'NO_DOC'}})()};})()`);
console.log('PREVIEW:', JSON.stringify(out.preview));
await shot('D:/DownLoad/hms-parent/_verify/inspect1-print-preview.png');

// 切到第二种单据
out.tab2 = await ev(`(function(){var t=document.querySelectorAll('.pvd-tab');if(t.length<2)return 'ONLY_ONE';t[1].click();return t[1].innerText.trim();})()`);
await sleep(2500);
out.tab2View = await ev(`(function(){var f=document.querySelector('.pvd-frame');try{return f.contentDocument.body.innerText.replace(/\\s+/g,' ').slice(0,160)}catch(e){return 'NO_DOC'}})()`);
console.log('TAB2:', out.tab2, '|', JSON.stringify(out.tab2View));
await shot('D:/DownLoad/hms-parent/_verify/inspect1-print-preview-tab2.png');

// 关闭预览
await ev(`(function(){var b=Array.from(document.querySelectorAll('.pvd-f button')).find(x=>x.innerText.trim()==='关闭');if(b)b.click();})()`);
await sleep(600);

// 三种引擎各跑一次「打印」
async function runEngine(v) {
  await setParam(v);
  await sleep(500);
  await ev(`window.__hmsPrintLog=[];`);
  netHits.length = 0;
  await ev(`document.querySelector('.print-wrap .rb').click()`);
  await sleep(v === 'JIMU' ? 15000 : 9000);
  const res = {};
  res.log = await ev(`JSON.stringify((window.__hmsPrintLog||[]).slice(-3))`);
  res.toast = await toastText();
  res.hiddenFrames = await ev(`Array.from(document.querySelectorAll('iframe')).filter(f=>f.src&&f.src.indexOf('jmreport')>-1).length`);
  res.jimuSrc = await ev(`(function(){var f=Array.from(document.querySelectorAll('iframe')).find(x=>x.src&&x.src.indexOf('jmreport')>-1);return f?f.src:''})()`);
  res.net = netHits.slice(-3);
  await shot(`D:/DownLoad/hms-parent/_verify/inspect1-print-${v.toLowerCase()}.png`);
  return res;
}
out.printJimu = await runEngine('JIMU');
console.log('PRINT_JIMU:', JSON.stringify(out.printJimu));
out.printItext = await runEngine('ITEXT');
console.log('PRINT_ITEXT:', JSON.stringify(out.printItext));
out.printHtml = await runEngine('HTML');
console.log('PRINT_HTML:', JSON.stringify(out.printHtml));

// 复原参数为 JIMU
await setParam('JIMU');
console.log('RESTORE:', await ev(`fetch('/admin/v2/print/guide-engine').then(r=>r.json()).then(j=>j.data.engine+'/'+j.data.engineLabel)`));
console.log('CONSOLE_ERRORS:', JSON.stringify(consoleErrors.slice(0, 8)));
fs.writeFileSync('D:/DownLoad/hms-parent/_verify/inspect1-print-result.json', JSON.stringify(out, null, 2));
console.log('DONE');
process.exit(0);
