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
const ev2 = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description ?? '');
const shot = async (p) => { const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(p, Buffer.from(s.data, 'base64')); };
await send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1000, deviceScaleFactor: 1, mobile: false });
// 回单位登记1
console.log('GO', await ev2(`(function(){document.querySelector('#app').__vue_app__.config.globalProperties.$router.push('/unit-register-1'); return 1})()`));
await sleep(3500);
console.log('SET', await ev2(`(function(){var el=document.querySelector('.ur1'); if(!el) return 'nopage'; const s=el.__vueParentComponent.setupState; const u=s.units.find(function(x){return x.name.indexOf('测试单位2')>=0}); s.selId=u.id; s.openId=u.id; s.subTab='roster'; s.assignConds=[{field:'name',value:'',min:null,max:null}]; s.assignConds=[]; return 'ok'})()`));
await sleep(600);
console.log('OPEN', await ev2(`(function(){var b=[...document.querySelectorAll('.ur1 button.dbtn')].find(function(x){return x.innerText.indexOf('套餐分配')>=0}); if(!b) return 'nobtn'; b.click(); return 'ok'})()`));
await sleep(1500);
console.log('FOOT', await ev2(`(function(){var d=document.querySelector('aside.drawer .df'); var b=[...d.querySelectorAll('button')].map(function(x){var q=x.getBoundingClientRect(); return x.innerText.trim()+'@'+Math.round(q.right)}); return JSON.stringify(b)})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-assign-drawer.png');
process.exit(0);
