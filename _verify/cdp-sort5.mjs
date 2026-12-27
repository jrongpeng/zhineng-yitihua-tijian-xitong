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
async function nav(path, wait = 6000) {
  await ev(`location.href = 'http://127.0.0.1:5173${path}'`);
  await sleep(wait);
  console.log('AT:', await ev('location.href'));
}

// 1) 单位套餐建立：展开第一条套餐看组合明细排序
await nav('/medicare/org-combo', 7000);
const r1 = await ev(`(async () => {
  const btns = [...document.querySelectorAll('button')].map(b => b.innerText.trim()).slice(0, 40);
  return JSON.stringify(btns)
})()`);
console.log('org-combo buttons:', r1);
const exp = await ev(`(async () => {
  const row = document.querySelector('.el-table__row');
  if (!row) return 'no-row';
  const cells = [...row.querySelectorAll('td, .el-table__cell')];
  const btn = [...row.querySelectorAll('button, .el-button, a')].find(b => /明细|展开|查看/.test(b.innerText));
  if (btn) { btn.click(); await new Promise(r => setTimeout(r, 1200)); return 'clicked:' + btn.innerText.trim(); }
  return 'cells=' + cells.length;
})()`);
console.log('expand:', exp);
await sleep(1500);
await shot('sort-2-org-combo');

// 2) 单位登记1：套餐明细
await nav('/unit-register-1', 8000);
const u = await ev(`(async () => {
  const tabs = [...document.querySelectorAll('.el-tabs__item, .seg, button, .tab')].map(x => x.innerText.trim()).filter(Boolean).slice(0, 30);
  return JSON.stringify(tabs)
})()`);
console.log('unit-register-1 tabs:', u);
await shot('sort-3-unit-register1');

// 3) 在检管理2：项目修改抽屉（组合项目左栏）
await nav('/inspect-2', 7000);
const i2 = await ev(`(async () => {
  const btn = [...document.querySelectorAll('button')].find(b => /项目修改/.test(b.innerText));
  if (!btn) return 'no-btn';
  btn.click();
  await new Promise(r => setTimeout(r, 2500));
  return 'dlg-rows=' + document.querySelectorAll('.el-dialog .el-table__row').length;
})()`);
console.log('inspect-2:', i2);
await sleep(1500);
await shot('sort-4-inspect2-itemlib');
ws.close(); process.exit(0);
