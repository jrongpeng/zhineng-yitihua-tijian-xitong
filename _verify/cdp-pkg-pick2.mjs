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
// 编辑「商务套餐2」
console.log('EDIT', await ev2(`(function(){const s=${S}; const p=(s.current.pkgList||[])[0]; if(!p) return 'nopkg'; s.editPkg(p); return 'ok:'+p.name})()`));
await sleep(2200);
console.log('FORM', await ev2(`(function(){const s=${S}; const f=s.pkgForm; return JSON.stringify({name:f&&f.name, n:(f&&f.items||[]).length, btns:[...document.querySelectorAll('.pickbar button')].map(function(b){return b.innerText.trim()})})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-pkg-edit-btns.png');
// 点「＋ 选择套餐」
console.log('DLG', await ev2(`(function(){const b=[...document.querySelectorAll('.pickbar button')].find(function(x){return x.innerText.indexOf('选择套餐')>=0}); if(!b) return 'nobtn'; b.click(); return 'ok'})()`));
await sleep(2200);
console.log('DLGSTATE', await ev2(`(function(){const s=${S}; return JSON.stringify({open:s.pkgPkgDlg, total:s.pkgPkgTotal, rows:(s.pkgPkgRows||[]).slice(0,4).map(function(r){return r.code+'/'+r.name+'/c'+r.comboCount}), el:!!document.querySelector('.pkgpk')})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-pkg-pick-dlg.png');
// 检索「入职」
console.log('SEARCH', await ev2(`(async function(){const s=${S}; s.pkgPkgQ='入职'; await s.searchPkgPkg(); return JSON.stringify({total:s.pkgPkgTotal, rows:(s.pkgPkgRows||[]).map(function(r){return r.code+'/'+r.name+'/c'+r.comboCount})})})()`));
await sleep(900);
await shot('D:/DownLoad/hms-parent/_design/unit-pkg-pick-search.png');
// 勾第一个并确定
console.log('PICK', await ev2(`(function(){const s=${S}; const rows=s.pkgPkgRows||[]; if(!rows.length) return 'norows'; s.pkgPkgPick=[rows[0].id]; return 'picked:'+rows[0].name})()`));
await sleep(500);
console.log('APPLY', await ev2(`(async function(){const s=${S}; const before=(s.pkgForm.items||[]).length; await s.applyPkgPkg(); const after=(s.pkgForm.items||[]).length; return JSON.stringify({before:before, after:after, added:after-before, price:s.pkgForm.price})})()`));
await sleep(1500);
console.log('MSG', await ev2(`(function(){var m=document.querySelector('.el-message'); return m? m.innerText.trim():'nomsg'})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-pkg-after-add.png');
process.exit(0);
