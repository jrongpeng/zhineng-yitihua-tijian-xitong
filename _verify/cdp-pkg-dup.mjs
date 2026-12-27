import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable'); await send('Runtime.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 300) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
const S = `document.querySelector('.ur1').__vueParentComponent.setupState`;
// 重复添加同一套餐：应提示「都已在明细里」
console.log('DUP', await ev2(`(async function(){const s=${S}; const before=(s.pkgForm.items||[]).length; s.pkgPkgQ='入职'; await s.searchPkgPkg(); const rows=s.pkgPkgRows||[]; const row=rows.find(function(r){return r.name==='入职（1）'}); s.pkgPkgPick=[row.id]; s.pkgPkgDlg=true; await s.applyPkgPkg(); return JSON.stringify({before:before, after:(s.pkgForm.items||[]).length})})()`));
await sleep(1200);
console.log('MSG', await ev2(`(function(){var ms=[...document.querySelectorAll('.el-message')].map(function(m){return m.innerText.trim()}); return JSON.stringify(ms)})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-pkg-dup.png');
process.exit(0);
