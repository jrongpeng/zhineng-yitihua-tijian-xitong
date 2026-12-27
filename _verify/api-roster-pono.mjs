// 验证：单位名单已预生成体检号的人来现场登记，保存时沿用名单体检号
const base = 'http://127.0.0.1:8079';
const login = await fetch(base + '/admin/auth/login', {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: 'admin', password: '123456' })
}).then((r) => r.json());
const tk = login.data.accessToken;
const body = {
  person: {
    name: '验号测试B', idCardNo: '340802199002022349', sexFlag: '2', phone: '13900002222',
    birthday: '1990-02-02', age: 36, physicalTypeFlag: '1', hospitalAreaFlag: '1',
    workUnit: '测试单位2', deptName: '信息技术部', registerDate: '2026-12-26', unitId: '1798125388514',
    contractId: '1798125388516', contractCode: 'HT260003'
  },
  order: {
    physicalTypeFlag: '1', examMethodFlag: '1', hospitalAreaFlag: '1', packageName: '商务套餐2',
    totalReceivable: 0, totalPaid: 0, printFlag: false, draft: false, sourceChannel: 'ONSITE'
  },
  items: [{
    tempId: 't1', parentTempId: '', itemType: '2', sourceType: '2', sourceId: 'ZH000087',
    name: '血常规', deptName: '检验科', unitPrice: 15, discount: 1, finalPrice: 15, qty: 1,
    payStatus: '0', execStatus: '0', payWay: '1'
  }],
  payments: [], logs: [], forceContinue: true, userName: 'admin'
};
const r = await fetch(base + '/admin/v2/reg/save', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + tk },
  body: JSON.stringify(body)
}).then((x) => x.json());
console.log('SAVE', JSON.stringify(r).slice(0, 600));
