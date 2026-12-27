import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173')) || tabs.find((t) => t.type === 'page');
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
await send('Page.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function shot(name) {
  const s = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(`D:/DownLoad/hms-parent/_design/${name}.png`, Buffer.from(s.data, 'base64'));
  console.log('shot', name);
}
await ev(`location.href = 'http://127.0.0.1:5173/inspect-1'`);
await sleep(9000);
console.log('rows:', await ev(`document.querySelectorAll('.el-table__row').length`));
// 展开第一条
const open = await ev(`(async () => {
  const c = document.querySelector('.el-table__expand-icon');
  if (!c) return 'no-expand';
  c.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  await new Promise(r => setTimeout(r, 1500));
  return 'expanded';
})()`);
console.log(open);
await sleep(1500);
const m = await ev(`(() => {
  const wrap = document.querySelector('.mini-scroll');
  if (!wrap) return 'no-mini-scroll';
  const t = wrap.querySelector('table');
  const ths = [...t.querySelectorAll('thead th')];
  return JSON.stringify({
    wrapW: Math.round(wrap.clientWidth),
    tableW: Math.round(t.getBoundingClientRect().width),
    cols: ths.map(th => th.innerText.trim() + ':' + Math.round(th.getBoundingClientRect().width))
  }, null, 1)
})()`);
console.log(m);
await shot('table-before');
ws.close(); process.exit(0);
