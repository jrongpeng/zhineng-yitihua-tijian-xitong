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

// 注入登录态
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2500);
console.log('LOGIN', await ev2(`(async function(){
  const r = await fetch('/admin/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({username:'admin',password:'123456'})}).then(x=>x.json());
  const d = r.data || {};
  localStorage.setItem('hms_token', d.accessToken || '');
  localStorage.setItem('hms_refresh_token', d.refreshToken || '');
  localStorage.setItem('hms_user', JSON.stringify(d.userInfo || {}));
  localStorage.setItem('hms_permissions', JSON.stringify((d.userInfo||{}).permissions || []));
  return 'token:' + (d.accessToken||'').slice(0,12) + ' perms:' + ((d.userInfo||{}).permissions||[]).length;
})()`));

await send('Page.navigate', { url: 'http://127.0.0.1:5173/unit-register-1' });
await sleep(4000);
await ev2(`(function(){var a=document.querySelector('#app').__vue_app__; window.__r=a.config.globalProperties.$router; return 'ok'})()`);
console.log('PATH', await ev2(`window.__r.currentRoute.value.path`));
console.log('ROWS', await ev2(`(function(){var rs=[...document.querySelectorAll('table tr.row')]; return rs.length+' :: '+rs.slice(0,3).map(function(r){return (r.innerText||'').replace(/\\s+/g,' ').slice(0,30)}).join(' | ')})()`));
console.log('OPEN', await ev2(`(function(){var rs=[...document.querySelectorAll('table tr.row')]; var t=rs.find(function(r){return (r.innerText||'').indexOf('测试单位2')>=0}); if(!t) return 'notfound'; t.click(); return 'clicked'})()`));
await sleep(2200);
console.log('TAB', await ev2(`(function(){var bs=[...document.querySelectorAll('button')]; var t=bs.find(function(b){return (b.innerText||'').indexOf('人员名单')>=0}); if(!t) return 'notab'; t.click(); return 'clicked:'+t.innerText.trim()})()`));
await sleep(3000);
console.log('HEAD', await ev2(`(function(){var t=document.querySelector('table.sub-tb.pr'); if(!t) return 'notable'; return JSON.stringify({cols:[...t.querySelectorAll('thead th')].map(function(x){return x.innerText.trim()}), first:[...t.querySelectorAll('tbody tr')].slice(0,3).map(function(r){return [...r.querySelectorAll('td')].map(function(c){return c.innerText.trim()}).slice(0,9)})})})()`));
await shot('D:/DownLoad/hms-parent/_design/unit-roster-visitno.png');
process.exit(0);
