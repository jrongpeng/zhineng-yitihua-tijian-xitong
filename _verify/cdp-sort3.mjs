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
async function nav(path, wait = 5000) {
  await send('Page.navigate', { url: 'http://127.0.0.1:5173' + path });
  await sleep(wait);
  console.log('AT:', await ev('location.href'));
}
console.log('URL:', await ev('location.href'));
await nav('/md/combo', 7000);
await shot('sort-1-md-combo');
await nav('/medicare/org-combo', 7000);
await shot('sort-2-org-combo');
ws.close(); process.exit(0);
