const PORT = 9333;
const tabs = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page' && t.url.includes('5173'));
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0; const pending = new Map(); const errs = [];
function send(method, params = {}) { return new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); ws.send(JSON.stringify({ id, method, params })); }); }
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result); } if (m.method === 'Runtime.exceptionThrown') errs.push((m.params.exceptionDetails.exception?.description || '').slice(0, 160)); };
await new Promise((r) => (ws.onopen = r));
await send('Runtime.enable');
const ev = (e) => send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }).then((r) => r.result.value ?? r.result.description);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// 关闭预览弹窗
await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-preview-dlg button')).find(x=>x.innerText.trim()==='关闭');if(b)b.click();return 'ok';})()`);
await sleep(800);

// 未勾选态提示
await ev(`(function(){var rows=document.querySelectorAll('.el-table__body-wrapper tbody tr .el-checkbox.is-checked');rows.forEach(r=>r.click());return rows.length;})()`);
await sleep(600);
await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-print-group .el-button')).find(x=>x.innerText.trim()==='打印');if(b){b.click();return 'ok';}return 'no';})()`);
await sleep(700);
console.log('WARN_MSG:', await ev(`(function(){var m=Array.from(document.querySelectorAll('.el-message')).map(x=>x.innerText.trim());return JSON.stringify(m);})()`));

// 勾选后打印 → 检查隐藏 iframe
await ev(`(function(){var cb=document.querySelector('.el-table__body-wrapper tbody tr .el-checkbox');if(cb)cb.click();return 'ok';})()`);
await sleep(800);
await ev(`(function(){var b=Array.from(document.querySelectorAll('.jimu-print-group .el-button')).find(x=>x.innerText.trim()==='打印');if(b){b.click();return 'ok';}return 'no';})()`);
await sleep(2500);
console.log('HIDDEN_IFRAMES:', await ev(`Array.from(document.querySelectorAll('iframe')).filter(f=>f.style.position==='fixed').map(f=>f.src.slice(0,100)).join(' | ')`));
console.log('OK_MSG:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.el-message')).map(x=>x.innerText.trim()))`));
console.log('ERRORS:', JSON.stringify(errs));
ws.close(); process.exit(0);
