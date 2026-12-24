const PORT=9333;
const login=await(await fetch('http://127.0.0.1:8079/admin/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({username:'admin',password:'123456'})})).json();
const token=login?.data?.accessToken, refresh=login?.data?.refreshToken||'', user=JSON.stringify(login?.data?.userInfo||{});
const tabs=await(await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
const tab=tabs.find(t=>t.type==='page'&&t.url.includes('5173'));
const ws=new WebSocket(tab.webSocketDebuggerUrl);
let seq=0;const pending=new Map();
function send(m,p={}){return new Promise((res,rej)=>{const id=++seq;pending.set(id,{res,rej});ws.send(JSON.stringify({id,method:m,params:p}))})}
ws.onmessage=(ev)=>{const m=JSON.parse(ev.data);if(m.id&&pending.has(m.id)){const p=pending.get(m.id);pending.delete(m.id);m.error?p.rej(new Error(JSON.stringify(m.error))):p.res(m.result)}};
await new Promise(r=>ws.onopen=r);
await send('Page.enable');await send('Runtime.enable');
const ev=(e)=>send('Runtime.evaluate',{expression:e,returnByValue:true,awaitPromise:true}).then(r=>r.result.value??r.result.description);
const sleep=(ms)=>new Promise(r=>setTimeout(r,ms));
console.log('BEFORE:', await ev('location.href + " | " + document.body.innerText.slice(0,80).replace(/\\s+/g," ")'));
await ev(`localStorage.setItem('hms_token','${token}');localStorage.setItem('hms_refresh_token','${refresh}');localStorage.setItem('hms_user',${JSON.stringify(user)});'OK'`);
await send('Page.navigate',{url:'http://127.0.0.1:5173/onsite-register'});
await sleep(9000);
console.log('AFTER:', await ev('location.href'));
console.log('BODY:', await ev(`document.body.innerText.replace(/\\s+/g,' ').slice(0,160)`));
console.log('FOLDCOUNT:', await ev(`document.querySelectorAll('.fold').length`));
process.exit(0);

