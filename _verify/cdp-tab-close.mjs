import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(method, params = {}) {
  return new Promise((res, rej) => {
    const id = ++seq;
    pending.set(id, { res, rej });
    ws.send(JSON.stringify({ id, method, params }));
  });
}
ws.onmessage = (e) => {
  const m = JSON.parse(e.data);
  if (m.id && pending.has(m.id)) {
    const p = pending.get(m.id);
    pending.delete(m.id);
    if (m.error) p.rej(new Error(JSON.stringify(m.error))); else p.res(m.result);
  }
  if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description || '').slice(0, 160));
};
await new Promise((r) => { ws.onopen = r; });
await send('Page.enable');
await send('Runtime.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 2, mobile: false });
async function ev(expr) {
  const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true });
  return r.result.value;
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(p) {
  const s = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(p, Buffer.from(s.data, 'base64'));
}

const TABLIST = "JSON.stringify(Array.from(document.querySelectorAll('.route-tabs .tab-text')).map(t=>t.innerText.trim()))";
const CLOSE = (title) => "(function(){var s=Array.from(document.querySelectorAll('.route-tabs .tab-label')).find(l=>l.innerText.trim()==='" + title + "');if(!s)return 'NO_TAB';var x=s.querySelector('.tab-close');if(!x)return 'NO_CLOSE';x.click();return 'CLICKED';})()";

await send('Page.navigate', { url: 'http://127.0.0.1:5173/md/operator' });
await sleep(6000);
console.log('TABS0:', await ev(TABLIST));

// 默认（false）：点关闭应立即关掉，不出现弹窗
console.log('CLOSE1:', await ev(CLOSE('主数据·操作人员')));
await sleep(1200);
console.log('DIALOG_AFTER_CLOSE1:', await ev("document.querySelectorAll('.el-message-box').length"));
console.log('TABS1:', await ev(TABLIST));

// 切参数为 true
const saved = await ev("fetch('/admin/v2/param/save',{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+localStorage.getItem('hms_token')},body:JSON.stringify({key:'tab.close.confirm',value:'true'})}).then(r=>r.json()).then(j=>j.code+'/'+JSON.stringify(j.data))");
console.log('SAVE_TRUE:', saved);
await ev("window.dispatchEvent(new CustomEvent('hms:param-changed',{detail:{key:'tab.close.confirm'}}))");
await sleep(1200);
console.log('TABS2:', await ev(TABLIST));

// 再关一次，应出现确认弹窗
const open = async () => {
  await send('Page.navigate', { url: 'http://127.0.0.1:5173/md/dept' });
  await sleep(4500);
};
await open();
console.log('TABS3:', await ev(TABLIST));
console.log('CLOSE2:', await ev(CLOSE('主数据·体检科室')));
await sleep(1500);
console.log('DIALOG_AFTER_CLOSE2:', await ev("(document.querySelector('.el-message-box')||{}).innerText"));
await shot('D:/DownLoad/hms-parent/_verify/operator-inspect/tab-close-confirm.png');
// 取消
await ev("(function(){var b=document.querySelector('.el-message-box__btns .el-button:not(.el-button--primary)');if(b)b.click();})()");
await sleep(600);
console.log('TABS_AFTER_CANCEL:', await ev(TABLIST));

// 恢复默认 false
const back = await ev("fetch('/admin/v2/param/save',{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+localStorage.getItem('hms_token')},body:JSON.stringify({key:'tab.close.confirm',value:'false'})}).then(r=>r.json()).then(j=>j.code+'/'+JSON.stringify(j.data))");
console.log('SAVE_FALSE:', back);
await ev("window.dispatchEvent(new CustomEvent('hms:param-changed',{detail:{key:'tab.close.confirm'}}))");
await sleep(800);
console.log('ERRS:', JSON.stringify(errs.slice(0, 3)));
ws.close();
process.exit(0);
