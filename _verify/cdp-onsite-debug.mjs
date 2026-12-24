const PORT=9333;
const tabs=await(await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab=tabs.find(t=>t.type==='page'&&t.url.includes('5173'));
const ws=new WebSocket(tab.webSocketDebuggerUrl);
let seq=0;const pending=new Map();const logs=[];const errs=[];
function send(m,p={}){return new Promise((res,rej)=>{const id=++seq;pending.set(id,{res,rej});ws.send(JSON.stringify({id,method:m,params:p}))})}
ws.onmessage=(ev)=>{const m=JSON.parse(ev.data);if(m.id&&pending.has(m.id)){const p=pending.get(m.id);pending.delete(m.id);m.error?p.rej(new Error(JSON.stringify(m.error))):p.res(m.result)}
 if(m.method==='Runtime.consoleAPICalled')logs.push((m.params.args||[]).map(a=>String(a.value||a.description||'')).join(' ').slice(0,200));
 if(m.method==='Runtime.exceptionThrown')errs.push((m.params.exceptionDetails.exception?.description||'').slice(0,200));};
await new Promise(r=>ws.onopen=r);
await send('Page.enable');await send('Runtime.enable');
const ev=(e)=>send('Runtime.evaluate',{expression:e,returnByValue:true,awaitPromise:true}).then(r=>r.result.value??r.result.description);
const sleep=(ms)=>new Promise(r=>setTimeout(r,ms));
await send('Page.navigate',{url:'http://127.0.0.1:5173/register'});
await sleep(8000);
console.log('REGISTER_BODY:', await ev(`document.body.innerText.replace(/\\s+/g,' ').slice(0,100)`));
await send('Page.navigate',{url:'http://127.0.0.1:5173/onsite-register'});
await sleep(9000);
console.log('ONSITE_BODY:', await ev(`document.body.innerText.replace(/\\s+/g,' ').slice(0,100)`));
console.log('HTML_LEN:', await ev('document.body.innerHTML.length'));
console.log('APP_EL:', await ev(`(document.querySelector('#app')||{}).innerHTML?.length||0`));
console.log('LOGS:', JSON.stringify(logs.slice(-6)));
console.log('ERRS:', JSON.stringify(errs.slice(-4)));
process.exit(0);
