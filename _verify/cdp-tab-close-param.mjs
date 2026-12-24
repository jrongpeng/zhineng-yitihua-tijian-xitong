import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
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
await send('Page.navigate', { url: 'http://127.0.0.1:5173/system' });
await sleep(6000);
await ev("(function(){var t=Array.from(document.querySelectorAll('.el-tabs__item')).find(x=>x.innerText.indexOf('参数中心')>-1);if(t)t.click();})()");
await sleep(2500);
console.log('ROW:', await ev("(function(){var trs=Array.from(document.querySelectorAll('.el-table__body-wrapper tbody tr'));var r=trs.find(t=>t.innerText.indexOf('tab.close.confirm')>-1);return r?r.innerText.replace(/\\s+/g,' | '):'NO_ROW';})()"));
console.log('COUNT:', await ev("document.querySelectorAll('.el-table__body-wrapper tbody tr').length"));
await shot('D:/DownLoad/hms-parent/_verify/operator-inspect/tab-close-param.png');
ws.close();
process.exit(0);
