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
// 分配抽屉 footer 修正后复拍
console.log('SET', await ev2(`(function(){const s=${S}; const u=s.units.find(function(x){return x.name.indexOf('测试单位2')>=0}); s.selId=u.id; s.openId=u.id; s.subTab='roster'; return 'ok'})()`));
await sleep(600);
console.log('OPEN', await ev2(`(function(){var b=[...document.querySelectorAll('.ur1 button.dbtn')].find(function(x){return x.innerText.indexOf('套餐分配')>=0}); b.click(); return 'ok'})()`));
await sleep(1600);
console.log('FOOT', await ev2(`(function(){var d=document.querySelector('aside.drawer .df'); if(!d) return 'no'; var r=d.getBoundingClientRect(); var b=[...d.querySelectorAll('button')].map(function(x){var q=x.getBoundingClientRect(); return x.innerText.trim()+'@'+Math.round(q.left)+'-'+Math.round(q.right)}); return JSON.stringify({foot:[Math.round(r.left),Math.round(r.right)], btns:b})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-assign-drawer.png');
// 关掉抽屉，回到名单
console.log('CLOSE', await ev2(`(function(){const s=${S}; s.drawer=''; return 'closed'})()`));
await sleep(500);
// 在检管理1：看名单预登记人员状态是否「登记」
console.log('NAV', await ev2(`(function(){location.hash='#/inspect-1'; return location.hash})()`));
await sleep(4000);
console.log('INSPECT', await ev2(`(function(){var t=document.querySelector('table'); if(!t) return 'notable'; var rows=[...t.querySelectorAll('tbody tr')].slice(0,4).map(function(r){return r.innerText.replace(/\\s+/g,' ').slice(0,80)}); return JSON.stringify({rows:rows})})()`));
await shot('D:/DownLoad/hms-parent/_design/inspect-1-after.png');
process.exit(0);
