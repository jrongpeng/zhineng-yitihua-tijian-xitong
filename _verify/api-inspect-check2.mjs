const base = 'http://127.0.0.1:8079';
const login = await fetch(base + '/admin/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: 'admin', password: '123456' }) }).then((r) => r.json());
const H = { Authorization: 'Bearer ' + login.data.accessToken };
const p = await fetch(base + '/admin/v2/inspect/page?current=1&size=3', { headers: H }).then((r) => r.json());
console.log('KEYS', Object.keys(p.data.records[0] || {}).join(','));
console.log('SAMPLE', JSON.stringify(p.data.records[0] || {}).slice(0, 700));
console.log('TOTAL', p.data.total);
// 搜名单人员郑露
const q = await fetch(base + '/admin/v2/inspect/page?current=1&size=20&key=' + encodeURIComponent('郑露'), { headers: H }).then((r) => r.json());
console.log('FIND', JSON.stringify((q.data.records || []).map((r) => ({ k: Object.fromEntries(Object.entries(r).filter(([k2]) => /no|status|name|pend/i.test(k2))) }))).slice(0, 900));
process.exit(0);
