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
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? (r.exceptionDetails ? JSON.stringify(r.exceptionDetails).slice(0, 400) : ''));
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });

const S = `document.querySelector('.ur1').__vueParentComponent.setupState`;
// 1. 打开套餐分配抽屉
console.log('OPEN', await ev2(`(function(){var b=[...document.querySelectorAll('.ur1 button.dbtn')].find(function(x){return x.innerText.indexOf('套餐分配')>=0}); if(!b) return 'nobtn'; b.click(); return 'clicked'})()`));
await sleep(1500);
console.log('DRAWER', await ev2(`(function(){var d=document.querySelector('aside.drawer'); if(!d) return 'noaside'; return JSON.stringify({on:d.className, title:(d.querySelector('h3,.dtitle,.dh b')||{}).innerText, rows:d.querySelectorAll('table.mini-tb tbody tr').length, pkgSel:(d.querySelector('.pickbar select')||{}).value})})()`));
// 2. 姓名筛选 郑露
console.log('FILTER', await ev2(`(function(){const s=${S}; s.assignConds=[{field:'name',value:'郑露',min:null,max:null}]; return 'rows:'+(s.assignRows||[]).length})()`));
await sleep(900);
// 3. 勾选（表头全选）
console.log('PICK', await ev2(`(function(){var d=document.querySelector('aside.drawer'); var t=d.querySelector('table.mini-tb thead input.chk'); if(!t) return 'nohead'; t.click(); const s=${S}; return 'picked:'+s.picked.size})()`));
await sleep(600);
console.log('SEL', await ev2(`(function(){const s=${S}; return JSON.stringify({pkg:s.assignPkgCode, pkgs:(s.currentPkgs||[]).map(function(p){return p.code+'/'+p.name})})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-assign-before.png');
// 4. 分配并写回名单
console.log('DO', await ev2(`(function(){var b=[...document.querySelectorAll('aside.drawer button')].find(function(x){return x.innerText.indexOf('分配并写回名单')>=0}); if(!b) return 'nobtn'; b.click(); return 'clicked'})()`));
await sleep(2500);
await shot('D:/DownLoad/hms-parent/_design/unit-assign-after.png');
console.log('MSG', await ev2(`(function(){var m=document.querySelector('.el-message'); return m? m.innerText.trim():'nomsg'})()`));
console.log('AFTER', await ev2(`(function(){var t=document.querySelector('table.sub-tb.pr'); if(!t) return 'notable'; var r=[...t.querySelectorAll('tbody tr')].find(function(x){return x.innerText.indexOf('郑露')>=0}); return r? r.innerText.replace(/\\s+/g,' ').slice(0,90):'norow'})()`));
process.exit(0);
