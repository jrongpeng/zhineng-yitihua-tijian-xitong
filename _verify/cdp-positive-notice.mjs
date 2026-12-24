import fs from 'fs';

const PORT = 9333;
const BASE = `http://127.0.0.1:${PORT}`;

const tabs = await (await fetch(`${BASE}/json/list`)).json();
const tab = tabs.find((t) => t.type === 'page');
const ws = new WebSocket(tab.webSocketDebuggerUrl);
let seq = 0;
const pending = new Map();
const consoleErrors = [];
const failedRequests = [];

function send(method, params = {}) {
  return new Promise((res, rej) => {
    const id = ++seq;
    pending.set(id, { res, rej });
    ws.send(JSON.stringify({ id, method, params }));
  });
}

ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) {
    const p = pending.get(m.id);
    pending.delete(m.id);
    m.error ? p.rej(new Error(JSON.stringify(m.error))) : p.res(m.result);
  }
  if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') {
    consoleErrors.push(m.params.args.map((a) => a.value ?? a.description ?? '').join(' ').slice(0, 300));
  }
  if (m.method === 'Runtime.exceptionThrown') {
    consoleErrors.push('EXCEPTION ' + (m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text || '').slice(0, 300));
  }
  if (m.method === 'Network.loadingFailed') {
    failedRequests.push(m.params.errorText);
  }
};

await new Promise((r) => (ws.onopen = r));
await send('Page.enable');
await send('Runtime.enable');
await send('Network.enable');

const ev = (expr) =>
  send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true }).then((r) => r.result.value);

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function shot(path) {
  const { data } = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(path, Buffer.from(data, 'base64'));
}

await send('Page.navigate', { url: 'http://127.0.0.1:5173/login' });
await sleep(4000);

// 登录（表单已预填 admin / 123456）
const loginState = await ev(`JSON.stringify({url:location.href, inputs:Array.from(document.querySelectorAll('input')).map(i=>i.value)})`);
console.log('LOGIN PAGE:', loginState);
await ev(`(function(){var b=document.querySelector('button.submit');if(b){b.click();return 'CLICKED';}return 'NO_BTN';})()`);
await sleep(9000);
console.log('AFTER LOGIN:', await ev(`JSON.stringify({url:location.href, token:(localStorage.getItem('hms_token')||'').slice(0,12)})`));

// 等待弹窗
let cards = 0;
for (let i = 0; i < 20; i++) {
  cards = await ev(`document.querySelectorAll('.pn-card').length`);
  if (cards > 0) break;
  await sleep(1000);
}
console.log('CARD COUNT:', cards);
console.log('CARD TEXTS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.pn-card')).map(c=>c.innerText.replace(/\\n/g,' | ')))`));
console.log('ACTION BUTTONS:', await ev(`JSON.stringify(Array.from(document.querySelectorAll('.pn-card:first-child .pn-act')).map(b=>b.innerText))`));
console.log('STYLE:', await ev(`(function(){var c=document.querySelector('.pn-stack');if(!c)return 'NO_STACK';var r=c.getBoundingClientRect();var s=getComputedStyle(c);return JSON.stringify({left:r.left,bottom:innerHeight-r.bottom,width:r.width,z:s.zIndex,position:s.position});})()`));

await shot('D:/DownLoad/hms-parent/_verify/positive-notice-popup.png');

// 点击第一条「已读」，验证移除 + 接口回写
console.log('CLICK READ:', await ev(`(function(){var b=document.querySelector('.pn-card .pn-act.read');if(b){b.click();return 'CLICKED';}return 'NO_BTN';})()`));
await sleep(1500);
console.log('CARD COUNT AFTER READ:', await ev(`document.querySelectorAll('.pn-card').length`));

// 查看详情弹窗
await ev(`(function(){var b=document.querySelector('.pn-card .pn-act.detail');if(b){b.click();return 'CLICKED';}return 'NO_BTN';})()`);
await sleep(1200);
console.log('DETAIL DIALOG:', await ev(`(function(){var d=document.querySelector('.el-dialog');return d?d.innerText.replace(/\\n/g,' | ').slice(0,300):'NO_DIALOG';})()`));
await shot('D:/DownLoad/hms-parent/_verify/positive-notice-detail.png');
await ev(`(function(){var b=Array.from(document.querySelectorAll('.el-dialog__footer button')).find(x=>x.innerText.includes('关闭'));if(b){b.click();return 'OK';}return 'NO';})()`);

console.log('CONSOLE ERRORS:', JSON.stringify(consoleErrors));
console.log('FAILED REQUESTS:', JSON.stringify(failedRequests.slice(0, 5)));
ws.close();
