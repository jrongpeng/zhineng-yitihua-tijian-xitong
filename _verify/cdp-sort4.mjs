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

await ev(`localStorage.clear(); sessionStorage.clear(); 'cleared'`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(4000);
console.log('at login:', await ev('location.href'));
const filled = await ev(`(() => {
  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
  const ins = [...document.querySelectorAll('input')];
  if (ins.length < 2) return 'no-inputs:' + ins.length;
  setter.call(ins[0], 'admin'); ins[0].dispatchEvent(new Event('input', { bubbles: true }));
  setter.call(ins[1], '123456'); ins[1].dispatchEvent(new Event('input', { bubbles: true }));
  const btn = [...document.querySelectorAll('button')].find(b => /登\\s*录/.test(b.innerText));
  if (btn) { btn.click(); return 'clicked'; }
  return 'no-btn'
})()`);
console.log('login attempt:', filled);
await sleep(5000);
console.log('after login:', await ev('location.href + " token=" + !!localStorage.getItem("hms_token")'));
await ev(`location.href = 'http://127.0.0.1:5173/md/combo'`);
await sleep(6000);
console.log('md/combo:', await ev('location.href + " rows=" + document.querySelectorAll(".el-table__row").length'));
await shot('sort-1-md-combo');
ws.close(); process.exit(0);
