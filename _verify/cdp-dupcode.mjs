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

await send('Page.reload', { ignoreCache: false });
await sleep(6500);
const S = `document.querySelector('.ur1').__vueParentComponent.setupState`;
console.log('SET', await ev2(`(function(){var el=document.querySelector('.ur1'); if(!el) return 'nopage'; const s=el.__vueParentComponent.setupState; const u=s.units.find(function(x){return x.name.indexOf('测试单位2')>=0}); s.selId=u.id; s.openId=u.id; s.subTab='roster'; return 'ok'})()`));
await sleep(1200);
console.log('MG', await ev2(`(function(){const s=${S}; s.openPkgMgr((s.current.contracts||[])[0]); return 'ok'})()`));
await sleep(1600);
console.log('ED', await ev2(`(function(){const s=${S}; s.editPkg((s.current.pkgList||[])[0]); return 'ok'})()`));
await sleep(2500);
// 清空明细，隔离测试 dupExtra
console.log('CLR', await ev2(`(function(){const s=${S}; s.pkgForm.items=[]; s.pkgForm.prices={}; return 'ok'})()`));
await sleep(400);
// 打开「选择组合项目」视图
console.log('PICK', await ev2(`(async function(){const s=${S}; await s.openPkgPick(); return 'ok'})()`));
await sleep(2500);
const P = `document.querySelector('.cp-main').__vueParentComponent.setupState`;
console.log('PANEL', await ev2(`(function(){var el=document.querySelector('.cp-main'); if(!el) return 'nopanel'; const p=el.__vueParentComponent.setupState; return JSON.stringify({flat:(p.flat||[]).length, dupCheck: p.dupCheck})})()`));

// 用例A：同名不同编号（外科（入职）001669 / 口腔科 000202），应「不拦」
console.log('A1', await ev2(`(async function(){const p=${P}; const r=(p.flat||[]).find(function(x){return x.comboName==='外科（入职）'}); if(!r) return 'norow1'; await p.toggleRow(r, true); return 'basket:'+p.basket.length})()`));
await sleep(900);
console.log('A2', await ev2(`(async function(){const p=${P}; const r=(p.flat||[]).find(function(x){return x.comboName==='口腔科'}); if(!r) return 'norow2'; await p.toggleRow(r, true); return 'basket:'+p.basket.length})()`));
await sleep(1200);
console.log('A_BOX', await ev2(`(function(){var b=document.querySelector('.el-message-box'); return b? b.innerText.replace(/\\s+/g,' ').slice(0,120):'NOBOX'})()`));
await shot('D:/DownLoad/hms-parent/_design/dup-A-samename.png');
// 关掉可能出现的弹窗
await ev2(`(function(){var b=document.querySelector('.el-message-box__btns button'); if(b) b.click(); return 1})()`);
await sleep(600);

// 用例B：同编号（TJ500492）不同组合，应「拦」
console.log('B1', await ev2(`(async function(){const s=${S}; const p=${P}; p.basket=[]; const r=(p.flat||[]).find(function(x){return x.comboName==='肿瘤五项（女）'}); if(!r) return 'norow1'; await p.toggleRow(r, true); return 'basket:'+p.basket.length})()`));
await sleep(900);
console.log('B2', await ev2(`(async function(){const p=${P}; const r=(p.flat||[]).find(function(x){return x.comboName==='肿瘤四项'}); if(!r) return 'norow2'; await p.toggleRow(r, true); return 'basket:'+p.basket.length})()`));
await sleep(1400);
console.log('B_BOX', await ev2(`(function(){var b=document.querySelector('.el-message-box'); return b? b.innerText.replace(/\\s+/g,' ').slice(0,260):'NOBOX'})()`));
await shot('D:/DownLoad/hms-parent/_design/dup-B-samecode.png');
process.exit(0);
