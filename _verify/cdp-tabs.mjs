const PORT=9333;
const tabs=await(await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
console.log(tabs.map(t=>t.type+' '+t.url).join('\n'));
process.exit(0);
