import fs from 'fs';
const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const target = tabs.find((t) => t.type === 'page' && /127\.0\.0\.1:5173/.test(t.url)) || tabs.find((t) => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(m, p = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method: m, params: p })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const r = await send('Runtime.evaluate', { expression: `(() => {
  const app = document.querySelector('#app').__vue_app__;
  const r = app.config.globalProperties.$router;
  const paths = r.getRoutes().filter(x => /md|combo|inspect/.test(x.path)).map(x => x.path + ' -> ' + (x.name||''));
  return JSON.stringify({ cur: location.href, paths, token: !!localStorage.getItem('hms_token'), perms: localStorage.getItem('hms_permissions') }, null, 1)
})()`, returnByValue: true });
console.log(r.result.value);
process.exit(0);
