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
async function nav(path, wait = 7000) {
  await ev(`location.href = 'http://127.0.0.1:5173${path}'`);
  await sleep(wait);
  console.log('AT:', await ev('location.href'));
}
await nav('/md/item', 8000);
console.log('item rows:', await ev(`[...document.querySelectorAll('.el-table__row')].slice(0,6).map(r=>[...r.querySelectorAll('td')].slice(2,4).map(t=>t.innerText.trim().replace(/\\s+/g,'')).join('/')).join(' | ')`));
await shot('sort-7-md-item');

await nav('/md/dept', 7000);
console.log('dept rows:', await ev(`[...document.querySelectorAll('.el-table__row')].slice(0,8).map(r=>r.querySelectorAll('td')[2] && r.querySelectorAll('td')[2].innerText.trim()).join(' | ')`));
await shot('sort-8-md-dept');

await nav('/inspect-1', 8000);
const opened = await ev(`(async () => {
  const btn = [...document.querySelectorAll('button')].find(b => b.innerText && b.innerText.trim() === '项目修改');
  if (!btn) return 'no-btn rows=' + document.querySelectorAll('.el-table__row').length;
  btn.click();
  await new Promise(r => setTimeout(r, 3000));
  return 'opened';
})()`);
console.log('inspect1:', opened);
await sleep(1200);
await shot('sort-9-inspect1-drawer');
ws.close(); process.exit(0);
