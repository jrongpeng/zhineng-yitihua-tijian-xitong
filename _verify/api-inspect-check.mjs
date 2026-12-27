const base = 'http://127.0.0.1:8079';
const login = await fetch(base + '/admin/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: 'admin', password: '123456' }) }).then((r) => r.json());
const tk = login.data.accessToken;
const H = { Authorization: 'Bearer ' + tk };
const p = await fetch(base + '/admin/v2/inspect/page?current=1&size=5', { headers: H }).then((r) => r.json());
console.log('TOTAL', p.data?.total, 'ROWS', (p.data?.records || []).map((r) => [r.peNo, r.name, r.statusText, r.rosterPending].join('/')).join(' | '));
// 找名单人员（无体检单）是否出现在在检管理
const p2 = await fetch(base + '/admin/v2/inspect/page?current=1&size=300&key=' + encodeURIComponent('郑露'), { headers: H }).then((r) => r.json());
console.log('SEARCH', JSON.stringify((p2.data?.records || []).map((r) => ({ peNo: r.peNo, name: r.name, st: r.statusText, pend: r.rosterPending }))));
process.exit(0);
