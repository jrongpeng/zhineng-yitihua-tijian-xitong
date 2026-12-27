import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && /127\.0\.0\.1:5173/.test(t.url)) || tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Page.enable');
await send('Runtime.enable');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function evalJs(expr) {
  const r = await send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true });
  if (r.exceptionDetails) throw new Error(JSON.stringify(r.exceptionDetails).slice(0, 300));
  return r.result?.value;
}
async function shot(name) {
  const s = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(`D:/DownLoad/hms-parent/_design/${name}.png`, Buffer.from(s.data, 'base64'));
  console.log('shot', name);
}

// 先落到登录前的端口页，写入登录态
await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(2000);
const login = await (await fetch('http://127.0.0.1:8079/admin/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: 'admin', password: '123456' }) })).json();
const d = login.data || {};
const tok = d.accessToken || d.token;
const rtok = d.refreshToken || d.refresh_token || tok;
await evalJs(`(() => {
  localStorage.setItem('hms_token', ${JSON.stringify(tok)});
  localStorage.setItem('hms_refresh_token', ${JSON.stringify(rtok)});
  localStorage.setItem('hms_user', JSON.stringify({ username: 'admin', name: '管理员', userId: 1, roles: ['admin'] }));
  localStorage.setItem('hms_permissions', JSON.stringify(['*']));
  return 'ok'
})()`);
await send('Page.navigate', { url: 'http://127.0.0.1:5173/dashboard' });
await sleep(4000);

async function go(path, wait = 2500) {
  await evalJs(`document.querySelector('#app').__vue_app__.config.globalProperties.$router.push('${path}')`);
  await sleep(wait);
}

await go('/md/combo', 4000);
await shot('sort-1-md-combo');

await go('/inspect-2', 3500);
await shot('sort-2-inspect-list');

console.log('done');
process.exit(0);
