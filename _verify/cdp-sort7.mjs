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
const res = await ev(`(async () => {
  const btns = [...document.querySelectorAll('button')].filter(b => b.innerText && b.innerText.trim() === '编辑');
  if (!btns.length) return 'no-edit';
  btns[0].click();
  await new Promise(r => setTimeout(r, 3500));
  const rows = [...document.querySelectorAll('.el-drawer .el-table__row, .el-dialog .el-table__row')];
  const txt = rows.slice(0, 14).map(r => [...r.querySelectorAll('td')].map(td => td.innerText.trim().replace(/\\s+/g,' ')).slice(0, 5).join(' | '));
  return JSON.stringify({ n: rows.length, txt }, null, 1);
})()`);
console.log(res);
await sleep(1200);
await shot('sort-6-package-combo-detail');
ws.close(); process.exit(0);
