const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map();
function send(method, params = {}) {
  return new Promise((res, rej) => {
    const id = ++seq;
    pending.set(id, { res, rej });
    ws.send(JSON.stringify({ id, method, params }));
  });
}
ws.onmessage = (e) => {
  const m = JSON.parse(e.data);
  if (m.id && pending.has(m.id)) {
    const p = pending.get(m.id);
    pending.delete(m.id);
    if (m.error) p.rej(new Error(JSON.stringify(m.error))); else p.res(m.result);
  }
};
await new Promise((r) => { ws.onopen = r; });
await send('Runtime.enable');
async function ev(expr) {
  const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true });
  return r.result.value;
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
console.log('CLICK:', await ev("(function(){var els=Array.from(document.querySelectorAll('.side *')).filter(e=>e.textContent.trim()==='主数据·操作人员');if(!els.length)return 'NONE';var el=els[els.length-1];el.click();return 'OK '+el.tagName+'.'+el.className;})()"));
await sleep(5000);
console.log('URL:', await ev('location.href'));
console.log('ROWS:', await ev("JSON.stringify(Array.from(document.querySelectorAll('tbody tr')).map(r=>r.innerText.replace(/\\s+/g,' | ').slice(0,150)))"));
ws.close();
process.exit(0);
