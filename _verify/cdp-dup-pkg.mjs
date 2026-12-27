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
// 退出选择视图，回到套餐编辑
console.log('BACK', await ev2(`(function(){const s=${S}; s.pkgPicking=false; return 'ok'})()`));
await sleep(800);
console.log('BEFORE', await ev2(`(function(){const s=${S}; return JSON.stringify({items:(s.pkgForm.items||[]).slice(), n:(s.pkgForm.items||[]).length})})()`));
// 选套餐「入职（1）」→ 与已有 7 个组合按编号查重
console.log('APPLY', await ev2(`(async function(){const s=${S}; s.pkgPkgDlg=true; s.pkgPkgQ='入职'; await s.searchPkgPkg(); const row=(s.pkgPkgRows||[]).find(function(r){return r.name==='入职（1）'}); if(!row) return 'norow'; s.pkgPkgPick=[row.id]; await s.applyPkgPkg(); return JSON.stringify({after:(s.pkgForm.items||[]).length})})()`));
await sleep(1500);
console.log('BOX', await ev2(`(function(){var b=document.querySelector('.el-message-box'); return b? b.innerText.replace(/\\s+/g,' ').slice(0,300):'NOBOX'})()`));
await shot('D:/DownLoad/hms-parent/_design/dup-pkg-apply.png');
process.exit(0);
