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

console.log('GO', await ev2(`(function(){document.querySelector('#app').__vue_app__.config.globalProperties.$router.push('/unit-register-1'); return 1})()`));
await sleep(3500);
// 打开「测试单位2」→ 套餐管理
console.log('OPEN', await ev2(`(function(){const s=document.querySelector('.ur1').__vueParentComponent.setupState; const u=s.units.find(function(x){return x.name.indexOf('测试单位2')>=0}); s.selId=u.id; s.openId=u.id; s.subTab='roster'; return 'ok'})()`));
await sleep(1200);
console.log('PKGMGR', await ev2(`(function(){const s=document.querySelector('.ur1').__vueParentComponent.setupState; const u=s.current; if(!u) return 'nocur'; var c=(u.contracts||[])[0]; s.openPkgMgr(c); return 'ok:'+(c&&c.no)})()`));
await sleep(1800);
console.log('PKGLIST', await ev2(`(function(){const s=document.querySelector('.ur1').__vueParentComponent.setupState; return JSON.stringify({drawer:s.drawer, pkgs:(s.current.pkgList||[]).map(function(p){return p.code+'/'+p.name})})})()`));
// 编辑第一个套餐
console.log('EDIT', await ev2(`(function(){const s=document.querySelector('.ur1').__vueParentComponent.setupState; const p=(s.current.pkgList||[])[0]; if(!p) return 'nopkg'; s.openPkgEdit(p); return 'ok:'+p.name})()`));
await sleep(2500);
console.log('FORM', await ev2(`(function(){const s=document.querySelector('.ur1').__vueParentComponent.setupState; const f=s.pkgForm; return JSON.stringify({name:f&&f.name, items:(f&&f.items||[]).slice(0,6), n:(f&&f.items||[]).length, btns:[...document.querySelectorAll('.pickbar button')].map(function(b){return b.innerText.trim()})})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-pkg-edit-btns.png');
// 点「选择套餐」
console.log('DLG', await ev2(`(function(){const b=[...document.querySelectorAll('.pickbar button')].find(function(x){return x.innerText.indexOf('选择套餐')>=0}); if(!b) return 'nobtn'; b.click(); return 'ok'})()`));
await sleep(2000);
console.log('DLGSTATE', await ev2(`(function(){const s=document.querySelector('.ur1').__vueParentComponent.setupState; return JSON.stringify({open:s.pkgPkgDlg, total:s.pkgPkgTotal, rows:(s.pkgPkgRows||[]).slice(0,5).map(function(r){return r.code+'/'+r.name+'/c'+r.comboCount}), el:!!document.querySelector('.pkgpk')})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-pkg-pick-dlg.png');
process.exit(0);
