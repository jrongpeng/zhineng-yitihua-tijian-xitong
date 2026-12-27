/* 单位四界面原型 · 共享操作层（新增/修改/删除 + 五种结算口径）
   被 unit-center-v1..v10 通过 <script src="unit-ops.js"></script> 引入。
   作用：1) 在各界面区块自动注入动作条  2) 统一弹窗（表单/删除确认/结算/反结算/组合选择/分配）
        3) 捕获点击，接管原型里的 toast 占位按钮。 */
(function () {
  if (window.__UOPS_READY__) return;
  window.__UOPS_READY__ = true;

  /* ================= 示例数据 ================= */
  var DB = {
    units: [
      { code: 'DW162667', name: '测试单位2', type: '企业', area: '杭州市西湖区', contact: '张主任', phone: '13800001111', addr: '杭州市西湖区文三路 100 号', people: 199 },
      { code: 'DW162666', name: '测试单位1', type: '机关', area: '杭州市拱墅区', contact: '李科长', phone: '13900002222', addr: '杭州市拱墅区莫干山路 8 号', people: 0 }
    ],
    contracts: [
      { no: 'HT260003', name: '测试单位2 2026 年度职工体检33', type: '职业健康体检', range: '2026-01-01 ~ 2026-12-31', people: 199, amount: 0, paid: 0, status: '执行中', unit: 'DW162667' },
      { no: 'HT260002', name: '测试单位2 2026 年度职工体检', type: '职业健康体检', range: '2026-01-01 ~ 2026-12-31', people: 0, amount: 0, paid: 0, status: '执行中', unit: 'DW162667' }
    ],
    pkgs: [
      { code: 'DT000001', name: '优选中青年套餐（男）', sex: '男', price: 480, std: 540, n: 12, people: 120 },
      { code: 'DT000002', name: '优选中青年套餐（女）', sex: '女', price: 520, std: 580, n: 14, people: 60 },
      { code: 'DT000003', name: '噪声岗职业健康套餐', sex: '不限', price: 360, std: 420, n: 9, people: 19 }
    ],
    people: [
      { name: '张三', sex: '男', age: 40, id: '340811198602055315', phone: '13800001111', dept: '生产部', post: '操作工', pkg: '优选中青年套餐（男）' },
      { name: '李四', sex: '女', age: 33, id: '340811199203124420', phone: '13900002222', dept: '质检部', post: '检验员', pkg: '优选中青年套餐（女）' },
      { name: '王五', sex: '男', age: 45, id: '340811198107081234', phone: '13700003333', dept: '设备部', post: '维修工', pkg: '噪声岗职业健康套餐' },
      { name: '赵六', sex: '女', age: 29, id: '340811199701155678', phone: '13600004444', dept: '行政部', post: '文员', pkg: '未分配' },
      { name: '周八', sex: '女', age: 38, id: '', phone: '13400006666', dept: '行政部', post: '主管', pkg: '未分配' }
    ],
    items: [
      { code: 'ZH000124', name: '高知体检生化', dept: '检验科', n: 47, std: 149, price: 149 },
      { code: 'ZH000125', name: '生化系列组合', dept: '检验科', n: 43, std: 186, price: 186 },
      { code: 'ZH000087', name: '血常规', dept: '检验科', n: 28, std: 15, price: 15 },
      { code: 'ZH000103', name: '尿流式分析', dept: '检验科', n: 18, std: 25, price: 25 },
      { code: 'ZH000399', name: '宫颈刮片', dept: '病理科', n: 1, std: 55, price: 55 },
      { code: 'ZH000433', name: 'TCT', dept: '病理科', n: 1, std: 160, price: 160 },
      { code: 'ZH000512', name: '甲状腺彩超', dept: 'B超室', n: 1, std: 120, price: 120 }
    ]
  };
  var DUPLICATE = { ZH000125: ['ZH000124'] }; // 与已选组合明细重复的组合

  /* 结算记录：key = contractNo */
  var SETTLE = {
    HT260003: {
      mode: '套餐', gross: 95640, discount: 10, paid: 95640, done: true, date: '2026-12-24', no: 'JS20261224001',
      rows: [
        { k: '优选中青年套餐（男）', n: 120, p: 480, a: 57600 },
        { k: '优选中青年套餐（女）', n: 60, p: 520, a: 31200 },
        { k: '噪声岗职业健康套餐', n: 19, p: 360, a: 6840 }
      ]
    }
  };

  var $ = function (id) { return document.getElementById(id); };
  function money(n) { return '¥' + Number(n || 0).toFixed(2).replace(/\B(?=(\d{3})+(?!\d))/g, ','); }
  function esc(s) { return String(s == null ? '' : s).replace(/[&<>"]/g, function (c) { return ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]; }); }

  /* ================= 样式 ================= */
  var css = ''
    + '.uo-mask{position:fixed;inset:0;background:rgba(16,28,40,.38);z-index:999980;display:flex;align-items:center;justify-content:center;padding:24px}'
    + '.uo-box{background:#fff;border-radius:12px;box-shadow:0 24px 70px rgba(12,26,40,.32);width:560px;max-width:94vw;max-height:88vh;display:flex;flex-direction:column;overflow:hidden;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;color:#16232E}'
    + '.uo-box.w640{width:660px}'
    + '.uo-hd{flex:0 0 auto;display:flex;align-items:center;gap:10px;padding:14px 18px;border-bottom:1px solid #EBF0F4}'
    + '.uo-hd b{font-size:14.5px;font-weight:700}'
    + '.uo-hd small{font-size:11.5px;color:#8A9CAB}'
    + '.uo-hd .x{margin-left:auto;border:0;background:#F4F7FA;width:26px;height:26px;border-radius:7px;color:#8A9CAB;font-size:14px;cursor:pointer;line-height:1}'
    + '.uo-bd{flex:1;min-height:0;overflow:auto;padding:18px}'
    + '.uo-ft{flex:0 0 auto;display:flex;align-items:center;gap:8px;justify-content:flex-end;padding:12px 18px;border-top:1px solid #EBF0F4;background:#FBFDFE}'
    + '.uo-ft .sp{flex:1}'
    + '.uo-btn{height:32px;padding:0 14px;border:1px solid #E1E8EE;background:#fff;border-radius:8px;font:inherit;font-size:13px;color:#42525F;cursor:pointer;white-space:nowrap}'
    + '.uo-btn:hover{border-color:#C7D6E2;background:#F9FBFD}'
    + '.uo-btn.pri{background:#0F766E;border-color:#0F766E;color:#fff;font-weight:600}'
    + '.uo-btn.pri:hover{background:#0C645E}'
    + '.uo-btn.dg{background:#DD4A3A;border-color:#DD4A3A;color:#fff;font-weight:600}'
    + '.uo-btn.dg:hover{background:#C33E30}'
    + '.uo-grid{display:grid;grid-template-columns:1fr 1fr;gap:16px 14px}'
    + '.uo-fl{position:relative;display:flex;flex-direction:column}'
    + '.uo-fl.full{grid-column:1/-1}'
    + '.uo-fl label{position:absolute;top:-8px;left:8px;background:#fff;padding:0 5px;font-size:10.5px;line-height:1.35;color:#8A9CAB;z-index:5;box-shadow:0 0 0 2px #fff;pointer-events:none}'
    + '.uo-fl input,.uo-fl select,.uo-fl textarea{height:34px;border:1px solid #DEE7ED;border-radius:8px;padding:0 10px;font:inherit;font-size:13px;color:#16232E;background:#fff;outline:0;width:100%}'
    + '.uo-fl select{appearance:none;-webkit-appearance:none;background-image:url("data:image/svg+xml;utf8,<svg xmlns=\'http://www.w3.org/2000/svg\' width=\'10\' height=\'6\'><path d=\'M1 1l4 4 4-4\' fill=\'none\' stroke=\'%238A9CAB\' stroke-width=\'1.4\'/></svg>");background-repeat:no-repeat;background-position:right 10px center;padding-right:26px}'
    + '.uo-fl textarea{height:60px;padding:8px 10px;resize:none}'
    + '.uo-fl input:focus,.uo-fl select:focus,.uo-fl textarea:focus{border-color:#0F766E;box-shadow:0 0 0 3px rgba(15,118,110,.1)}'
    + '.uo-fl input[readonly]{background:#F6F9FB;color:#5C6F7D}'
    + '.uo-tip{font-size:11.5px;color:#8A9CAB;margin-top:10px;line-height:1.6}'
    + '.uo-tip b{color:#C2410C;font-weight:600}'
    + '.uo-tbl{width:100%;border-collapse:collapse;font-size:12.5px}'
    + '.uo-tbl th{text-align:left;font-weight:500;font-size:11.5px;color:#8A9CAB;padding:8px 9px;background:#F8FAFC;border-bottom:1px solid #EBF0F4;white-space:nowrap}'
    + '.uo-tbl td{padding:8px 9px;border-bottom:1px solid #F1F5F8;color:#42525F}'
    + '.uo-tbl td b{color:#16232E}'
    + '.uo-tbl .num{text-align:right;font-variant-numeric:tabular-nums}'
    + '.uo-tbl tr.on td{background:#F0F9F7}'
    + '.uo-modes{display:flex;gap:8px;margin-bottom:14px}'
    + '.uo-modes button{flex:1;height:38px;border:1px solid #E1E8EE;background:#fff;border-radius:9px;font:inherit;font-size:12.5px;color:#42525F;cursor:pointer;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:1px;line-height:1.2}'
    + '.uo-modes button small{font-size:10.5px;color:#93A5B2}'
    + '.uo-modes button.on{border-color:#0F766E;background:#F0F9F7;color:#0F766E;font-weight:700}'
    + '.uo-modes button.on small{color:#3C8C82}'
    + '.uo-kv{display:grid;grid-template-columns:repeat(3,1fr);gap:10px;margin-bottom:14px}'
    + '.uo-kv div{background:#F8FAFC;border:1px solid #EBF0F4;border-radius:9px;padding:9px 11px}'
    + '.uo-kv .k{font-size:11px;color:#8A9CAB}'
    + '.uo-kv .v{font-size:16px;font-weight:700;margin-top:2px}'
    + '.uo-kv .v small{font-size:11px;font-weight:400;color:#8A9CAB}'
    + '.uo-badge{display:inline-block;font-size:11px;padding:1px 7px;border-radius:4px;background:#EEF3F7;color:#42525F}'
    + '.uo-badge.ok{background:#E6F5F0;color:#0F766E}'
    + '.uo-badge.warn{background:#FBEEE9;color:#B4453A}'
    + '.uo-check{width:14px;height:14px;accent-color:#0F766E}'
    + '.uo-bar{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-top:10px;padding-top:10px;border-top:1px dashed #E5EBF1}'
    + '.uo-bar .lb{font-size:10.5px;color:#98A9B5;letter-spacing:.4px;margin-right:2px}'
    + '.uo-bar button{height:26px;padding:0 9px;border:1px solid #E1E8EE;background:#fff;border-radius:6px;font:inherit;font-size:11.5px;color:#42525F;cursor:pointer;white-space:nowrap}'
    + '.uo-bar button:hover{border-color:#BFD8E4;background:#F7FBFD}'
    + '.uo-bar button.pri{border-color:#0F766E;color:#0F766E;background:#F2FAF8}'
    + '.uo-bar button.dg{color:#B4453A}'
    + '.uo-status{position:fixed;left:50%;transform:translateX(-50%);bottom:14px;z-index:999970;display:none;align-items:center;gap:10px;background:#0F2430;color:#fff;font-size:12px;padding:8px 14px;border-radius:9px;box-shadow:0 10px 26px rgba(10,25,35,.28);max-width:96vw}'
    + '.uo-status.on{display:flex}'
    + '.uo-status span,.uo-status b{white-space:nowrap}'
    + '.uo-status .opt{color:#7C93A2}'
    + '.uo-status .uo-x{border:0;background:#1F3B4A;color:#A9C3CE;font:inherit;font-size:11px;width:18px;height:18px;border-radius:5px;cursor:pointer;line-height:1}'
    + '.uo-status b{font-weight:600}'
    + '.uo-status .ok{color:#5FD3B8}'
    + '.uo-toast{position:fixed;left:50%;top:16px;transform:translate(-50%,-12px);background:#16232E;color:#fff;font-size:12.5px;padding:8px 15px;border-radius:8px;opacity:0;transition:.2s;z-index:999999;pointer-events:none}'
    + '.uo-toast.on{opacity:1;transform:translate(-50%,0)}'
    + '.uo-desk{position:fixed;right:14px;bottom:64px;width:238px;background:#fff;border:1px solid #E1E8EE;border-radius:11px;box-shadow:0 14px 34px rgba(12,26,40,.16);z-index:999960;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;overflow:hidden}'
    + '.uo-desk .dh{display:flex;align-items:center;gap:6px;padding:8px 11px;background:#F7FAFC;border-bottom:1px solid #EBF0F4;cursor:pointer;user-select:none}'
    + '.uo-desk .dh b{font-size:12px;color:#16232E}'
    + '.uo-desk .dh span{margin-left:auto;font-size:10.5px;color:#8A9CAB}'
    + '.uo-desk .db{padding:8px 10px 10px;max-height:54vh;overflow:auto}'
    + '.uo-desk .gr{margin-bottom:8px}'
    + '.uo-desk .gr .t{font-size:10px;color:#98A9B5;letter-spacing:.5px;margin:0 0 4px 1px}'
    + '.uo-desk .bs{display:grid;grid-template-columns:1fr 1fr;gap:4px}'
    + '.uo-desk button{height:24px;border:1px solid #E1E8EE;background:#fff;border-radius:5px;font:inherit;font-size:11px;color:#42525F;cursor:pointer;padding:0 4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}'
    + '.uo-desk button:hover{border-color:#BFD8E4;background:#F7FBFD}'
    + '.uo-desk button.pri{color:#0F766E;border-color:#BFE0DA;background:#F2FAF8}'
    + '.uo-desk button.dg{color:#B4453A}'
    + '.uo-desk.mini .db{display:none}';
  var st = document.createElement('style');
  st.textContent = css;
  document.head.appendChild(st);

  /* ================= 基础组件 ================= */
  var toastEl = null;
  function toast(msg) {
    if (!toastEl) { toastEl = document.createElement('div'); toastEl.className = 'uo-toast'; document.body.appendChild(toastEl); }
    toastEl.textContent = msg;
    toastEl.classList.add('on');
    clearTimeout(toastEl._t);
    toastEl._t = setTimeout(function () { toastEl.classList.remove('on'); }, 1800);
  }

  var maskEl = null, maskStack = [];
  function closeTop() {
    if (maskEl && maskEl.parentNode) maskEl.parentNode.removeChild(maskEl);
    maskEl = maskStack.length ? maskStack.pop() : null;
    if (maskEl) maskEl.style.display = '';
  }
  function closeAll() {
    while (maskEl) {
      if (maskEl.parentNode) maskEl.parentNode.removeChild(maskEl);
      maskEl = maskStack.length ? maskStack.pop() : null;
    }
    maskStack.length = 0;
  }
  var closeModal = closeAll;
  function openModal(opt) {
    if (maskEl) { maskEl.style.display = 'none'; maskStack.push(maskEl); }
    var mask = document.createElement('div');
    mask.className = 'uo-mask';
    mask.innerHTML = '<div class="uo-box' + (opt.wide ? ' w640' : '') + '">'
      + '<div class="uo-hd"><b>' + esc(opt.title) + '</b><small>' + esc(opt.sub || '') + '</small>'
      + '<button class="x" data-close="1">✕</button></div>'
      + '<div class="uo-bd">' + opt.body + '</div>'
      + '<div class="uo-ft">' + (opt.foot || '<button class="uo-btn" data-close="1">关闭</button>') + '</div></div>';
    document.body.appendChild(mask);
    maskEl = mask;
    mask.addEventListener('click', function (e) {
      if (e.target === mask || e.target.getAttribute('data-close')) closeTop();
    });
    if (opt.onMount) opt.onMount(mask);
    return mask;
  }

  function field(label, val, opt) {
    opt = opt || {};
    var tag = opt.area ? 'textarea' : 'input';
    var inner = opt.area
      ? '<textarea placeholder="' + esc(opt.ph || '') + '"' + (opt.ro ? ' readonly' : '') + '>' + esc(val) + '</textarea>'
      : '<input value="' + esc(val) + '"' + (opt.ro ? ' readonly' : '') + ' placeholder="' + esc(opt.ph || '') + '"/>';
    return '<div class="uo-fl' + (opt.full ? ' full' : '') + '"><label>' + esc(label) + '</label>' + inner + '</div>';
  }
  function selectField(label, val, options) {
    return '<div class="uo-fl"><label>' + esc(label) + '</label><select>' + options.map(function (o) {
      return '<option' + (o === val ? ' selected' : '') + '>' + esc(o) + '</option>';
    }).join('') + '</select></div>';
  }

  /* ================= 单位档案 新增/修改/删除 ================= */
  function unitForm(mode, u) {
    u = u || { code: 'DW' + Date.now().toString().slice(-6), name: '', type: '企业', area: '', contact: '', phone: '', addr: '', people: 0 };
    var isNew = mode === 'new';
    openModal({
      title: isNew ? '新增单位' : '修改单位',
      sub: isNew ? '编码保存后自动生成' : u.code,
      body: '<div class="uo-grid">'
        + field('单位名称', u.name, { ph: '如：测试单位3' })
        + field('单位编码', u.code, { ro: true })
        + selectField('单位类型', u.type, ['企业', '机关', '事业', '社会团体'])
        + field('所在地区', u.area, { ph: '如：杭州市西湖区' })
        + field('联系人', u.contact)
        + field('联系电话', u.phone)
        + field('单位地址', u.addr, { full: true })
        + '</div><div class="uo-tip">新增单位后可继续：① 新增合同 → ② 导入人员名单 → ③ 建套餐并分配 → ④ 结算。</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button>'
        + '<button class="uo-btn pri" data-act="unit-save">' + (isNew ? '保存并新增合同' : '保存') + '</button>',
      onMount: function (m) {
        m.querySelector('[data-act="unit-save"]').onclick = function () {
          var name = m.querySelectorAll('.uo-fl input')[0].value.trim();
          if (!name) { toast('请填写单位名称'); return; }
          if (isNew) DB.units.push({ code: u.code, name: name, type: '企业', area: '', contact: '', phone: '', addr: '', people: 0 });
          else u.name = name;
          closeModal(); toast(isNew ? '单位已新增（' + name + '），接着建合同' : '单位信息已保存'); refreshStatus(true);
        };
      }
    });
  }

  function delConfirm(kind, name, after) {
    openModal({
      title: '删除' + kind,
      sub: name || '',
      body: '<div style="font-size:13px;line-height:1.8;color:#42525F">确认删除 <b style="color:#16232E">' + esc(name) + '</b> 这个' + kind + '吗？</div>'
        + '<div class="uo-tip"><b>删除不可恢复。</b>' + (kind === '单位' ? '单位下已有合同时需先删除合同与名单。' : kind === '合同' ? '合同下的名单与结算记录会一并失效。' : kind === '套餐' ? '已分配到人员的套餐需先取消分配。' : '删除后该人员不计入名单人数。') + '</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button><button class="uo-btn dg" data-act="ok">确认删除</button>',
      onMount: function (m) {
        m.querySelector('[data-act="ok"]').onclick = function () { closeModal(); toast('已删除' + kind + '：' + name); if (after) after(); };
      }
    });
  }

  /* ================= 合同 新增/修改/删除 ================= */
  function contractForm(mode, c, unitName) {
    var isNew = mode === 'new';
    c = c || { no: 'HT26' + String(Math.floor(Math.random() * 9000) + 1000), name: (unitName || '') + ' 2027 年度职工体检', type: '职业健康体检', range: '2027-01-01 ~ 2027-12-31', people: '', amount: '0.00', paid: 0, status: '执行中' };
    openModal({
      title: isNew ? '新增合同' : '修改合同',
      sub: unitName || '测试单位2',
      body: '<div class="uo-grid">'
        + field('合同名称', c.name, { full: true })
        + field('合同编号', c.no, { ro: true })
        + selectField('体检类型', c.type, ['职业健康体检', '普通健康体检', '入职体检', '放射人员体检'])
        + field('合同期', c.range, { ph: '2027-01-01 ~ 2027-12-31' })
        + field('约定人数', c.people, { ph: '按名单自动统计' })
        + field('合同金额', c.amount, { ph: '按套餐协议价 × 人数自动计算' })
        + '</div><div class="uo-tip">同一单位多份合同时，现场登记按所选合同过滤人员；已结束合同不进搜索结果。</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button><button class="uo-btn pri" data-act="save">保存合同</button>',
      onMount: function (m) {
        m.querySelector('[data-act="save"]').onclick = function () {
          var name = m.querySelectorAll('.uo-fl input')[0].value.trim();
          if (!name) { toast('请填写合同名称'); return; }
          if (isNew) DB.contracts.unshift({ no: c.no, name: name, type: c.type, range: c.range, people: 0, amount: 0, paid: 0, status: '执行中', unit: 'DW162667' });
          else c.name = name;
          closeModal(); toast(isNew ? '合同已新增：' + c.no : '合同已保存'); refreshStatus(true);
        };
      }
    });
  }

  /* ================= 人员 新增/修改/删除 ================= */
  function personForm(mode, p) {
    var isNew = mode === 'new';
    p = p || { name: '', sex: '男', age: '', id: '', phone: '', dept: '', post: '', pkg: '未分配' };
    openModal({
      title: isNew ? '新增人员' : '修改人员',
      sub: '合同 HT260003 · 名单 199 人',
      body: '<div class="uo-grid">'
        + field('姓名', p.name)
        + selectField('性别', p.sex, ['男', '女'])
        + field('身份证号', p.id, { full: true, ph: '18 位，回车自动带出生日期/性别/年龄' })
        + field('手机号', p.phone)
        + field('年龄', p.age)
        + field('部门', p.dept)
        + field('岗位', p.post)
        + '</div><div class="uo-tip">身份证号会做 GB 11643 校验位校验；校验不通过不允许保存。</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button><button class="uo-btn pri" data-act="save">' + (isNew ? '保存并加入名单' : '保存') + '</button>',
      onMount: function (m) {
        m.querySelector('[data-act="save"]').onclick = function () {
          var ins = m.querySelectorAll('.uo-fl input');
          var name = ins[0].value.trim();
          if (!name) { toast('请填写姓名'); return; }
          if (isNew) DB.people.push({ name: name, sex: p.sex, age: ins[1].value, id: ins[2].value, phone: ins[3].value, dept: ins[4].value, post: ins[5].value, pkg: '未分配' });
          closeModal(); toast(isNew ? '人员已加入名单：' + name : '人员信息已保存'); refreshStatus(true);
        };
      }
    });
  }

  /* ================= 套餐 新增/修改/删除 + 组合选择 ================= */
  function pkgForm(mode, p) {
    var isNew = mode === 'new';
    p = p || { code: 'DT' + String(Math.floor(Math.random() * 900000) + 100000), name: '', sex: '不限', price: 0, std: 0, items: [] };
    var picked = (p.items || DB.items.slice(0, 3)).slice();
    function rows() {
      return picked.map(function (it, i) {
        return '<tr><td><b>' + it.name + '</b><div style="font-size:10.5px;color:#93A5B2;font-family:ui-monospace,Menlo,monospace">' + it.code + '</div></td>'
          + '<td>' + it.dept + '</td><td class="num">' + it.n + '</td><td class="num">' + money(it.std) + '</td>'
          + '<td class="num"><input class="uo-fl-i" data-i="' + i + '" value="' + it.price + '" style="width:76px;height:26px;text-align:right;border:1px solid #DEE7ED;border-radius:5px;font:inherit;padding:0 5px"/></td>'
          + '<td><button class="uo-btn" style="height:24px;font-size:11px;padding:0 7px" data-rm="' + i + '">移除</button></td></tr>';
      }).join('') || '<tr><td colspan="6" style="color:#93A5B2;padding:14px">还没选组合项目</td></tr>';
    }
    function sumStd() { return picked.reduce(function (a, x) { return a + Number(x.std); }, 0); }
    function sumPri() { return picked.reduce(function (a, x) { return a + Number(x.price); }, 0); }

    openModal({
      title: isNew ? '新增单位套餐' : '修改单位套餐',
      sub: p.code,
      wide: true,
      body: '<div class="uo-grid" style="margin-bottom:14px">'
        + field('套餐名称', p.name, { ph: '如：优选中青年套餐（男）' })
        + field('套餐编码', p.code, { ro: true })
        + selectField('适用性别', p.sex, ['不限', '男', '女'])
        + field('套餐协议单价', p.price, { ph: '可手改，默认取组合协议价合计' })
        + '</div>'
        + '<div style="margin:6px 0 6px"><div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap">'
        + '<b style="font-size:13px;flex:0 0 auto">组合项目明细</b>'
        + '<span class="uo-badge" id="uoSum" style="flex:0 0 auto">原价 ' + money(sumStd()) + ' · 协议价 ' + money(sumPri()) + '</span>'
        + '<span style="flex:1"></span><button class="uo-btn" data-act="pick" style="flex:0 0 auto">＋ 选择组合项目</button></div></div>'
        + '<table class="uo-tbl"><thead><tr><th>组合项目</th><th>科室</th><th class="num">含项目</th><th class="num">原价</th><th class="num">协议单价</th><th style="width:56px"></th></tr></thead>'
        + '<tbody id="uoPkgRows">' + rows() + '</tbody></table>'
        + '<div class="uo-tip">协议单价默认按组内各体检项目单价相加；单项价全为 0 时回退组合原价，可手工改。<b>与已选组合有相同体检项目时不允许加入</b>（会弹「组合项目明细重复」）。</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button><button class="uo-btn pri" data-act="save">' + (isNew ? '保存套餐' : '保存') + '</button>',
      onMount: function (m) {
        function rerender() { m.querySelector('#uoPkgRows').innerHTML = rows(); bind(); m.querySelector('#uoSum').textContent = '原价 ' + money(sumStd()) + ' · 协议价 ' + money(sumPri()); }
        function bind() {
          m.querySelectorAll('[data-rm]').forEach(function (b) {
            b.onclick = function () { picked.splice(Number(b.getAttribute('data-rm')), 1); rerender(); };
          });
          m.querySelectorAll('.uo-fl-i').forEach(function (inp) {
            inp.oninput = function () {
              picked[Number(inp.getAttribute('data-i'))].price = Number(inp.value) || 0;
              m.querySelector('#uoSum').textContent = '原价 ' + money(sumStd()) + ' · 协议价 ' + money(sumPri());
            };
          });
        }
        bind();
        m.querySelector('[data-act="pick"]').onclick = function () {
          comboPick(picked, function (list) { picked = list; rerender(); });
        };
        m.querySelector('[data-act="save"]').onclick = function () {
          var ins = m.querySelectorAll('.uo-grid .uo-fl input');
          var name = ins[0].value.trim();
          if (!name) { toast('请填写套餐名称'); return; }
          if (!picked.length) { toast('请至少添加一个组合项目'); return; }
          if (isNew) DB.pkgs.push({ code: p.code, name: name, sex: p.sex, price: sumPri(), std: sumStd(), n: picked.length, people: 0 });
          else { p.name = name; p.price = sumPri(); p.std = sumStd(); p.n = picked.length; }
          closeModal(); toast(isNew ? '套餐已新增：' + name : '套餐已保存'); refreshStatus(true);
        };
      }
    });
  }

  /* 组合选择器：勾选 + 明细重复拦截 */
  function comboPick(selected, done) {
    var sel = selected.slice();
    function has(it) { return sel.some(function (x) { return x.code === it.code; }); }
    function dupOf(it) {
      var rules = DUPLICATE[it.code] || [];
      return sel.filter(function (x) { return rules.indexOf(x.code) >= 0 || (DUPLICATE[x.code] || []).indexOf(it.code) >= 0; });
    }
    openModal({
      title: '选择组合项目',
      sub: '按科室平铺 · 勾选即选中，取消勾选即移除',
      wide: true,
      body: '<div class="uo-tip" style="margin:0 0 10px">只列组合项目整组带入；与已选组合明细有相同体检项目时弹提醒并阻止加入。</div>'
        + '<table class="uo-tbl"><thead><tr><th style="width:34px"></th><th>组合项目</th><th>科室</th><th class="num">含项目</th><th class="num">原价</th></tr></thead><tbody id="uoPick">'
        + DB.items.map(function (it, i) {
          return '<tr' + (has(it) ? ' class="on"' : '') + '><td><input type="checkbox" class="uo-check" data-p="' + i + '" ' + (has(it) ? 'checked' : '') + '/></td>'
            + '<td><b>' + it.name + '</b><div style="font-size:10.5px;color:#93A5B2;font-family:ui-monospace,Menlo,monospace">' + it.code + '</div></td>'
            + '<td>' + it.dept + '</td><td class="num">' + it.n + '</td><td class="num">' + money(it.std) + '</td></tr>';
        }).join('')
        + '</tbody></table>',
      foot: '<span style="flex:1;font-size:12px;color:#5C6F7D">已选 <b id="uoPickN">' + sel.length + '</b> 个组合 · 原价 <b id="uoPickS">' + money(sel.reduce(function (a, x) { return a + x.std; }, 0)) + '</b></span>'
        + '<button class="uo-btn" data-close="1">取消</button><button class="uo-btn pri" data-act="ok">确定并带回</button>',
      onMount: function (m) {
        function sync() {
          m.querySelector('#uoPickN').textContent = sel.length;
          m.querySelector('#uoPickS').textContent = money(sel.reduce(function (a, x) { return a + x.std; }, 0));
        }
        m.querySelectorAll('[data-p]').forEach(function (cb) {
          cb.onchange = function () {
            var it = DB.items[Number(cb.getAttribute('data-p'))];
            var tr = cb.closest('tr');
            if (cb.checked) {
              var dups = dupOf(it);
              if (dups.length) {
                cb.checked = false;
                openModal({
                  title: '组合项目明细重复',
                  sub: '不能加入',
                  body: '<div style="font-size:13px;line-height:1.8">「<b>' + it.name + '</b>」与已选组合「<b>' + dups[0].name + '</b>」有相同的体检项目，重复计费。</div>'
                    + '<div class="uo-tip">请先移除已选组合，或改选其他组合项目。</div>',
                  foot: '<span class="sp"></span><button class="uo-btn pri" data-close="1">我知道了</button>'
                });
                return;
              }
              sel.push(it); tr.classList.add('on');
            } else {
              sel = sel.filter(function (x) { return x.code !== it.code; });
              tr.classList.remove('on');
            }
            sync();
          };
        });
        m.querySelector('[data-act="ok"]').onclick = function () { closeTop(); if (done) done(sel); toast('已带入 ' + sel.length + ' 个组合项目'); };
      }
    });
  }

  /* 套餐分配 */
  function assignPkg() {
    openModal({
      title: '套餐分配',
      sub: '合同 HT260003 · 名单 199 人',
      wide: true,
      body: '<div class="uo-grid" style="grid-template-columns:1fr 1fr;margin-bottom:12px">'
        + '<div class="uo-fl"><label>分配套餐</label><select>' + DB.pkgs.map(function (p) { return '<option>' + p.name + ' · ' + money(p.price) + '</option>'; }).join('') + '</select></div>'
        + '<div class="uo-fl"><label>范围</label><select><option>选中人员</option><option>按部门批量</option><option>全部未分配人员</option></select></div></div>'
        + '<table class="uo-tbl"><thead><tr><th style="width:34px"></th><th>姓名</th><th>性别/年龄</th><th>部门</th><th>当前套餐</th></tr></thead><tbody>'
        + DB.people.map(function (p, i) {
          var none = p.pkg === '未分配';
          return '<tr><td><input type="checkbox" class="uo-check" ' + (none ? 'checked' : '') + '/></td><td><b>' + p.name + '</b></td>'
            + '<td>' + p.sex + ' · ' + (p.age || '—') + '</td><td>' + p.dept + '</td>'
            + '<td>' + (none ? '<span class="uo-badge warn">未分配</span>' : p.pkg) + '</td></tr>';
        }).join('')
        + '</tbody></table><div class="uo-tip">未分配套餐的人员不计入结算。</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button><button class="uo-btn pri" data-act="ok">分配并写回名单</button>',
      onMount: function (m) {
        m.querySelector('[data-act="ok"]').onclick = function () { closeModal(); toast('已分配 2 人，名单已更新'); refreshStatus(true); };
      }
    });
  }

  /* ================= 结算：结算 / 反结算 / 按套餐·按人员·按项目 ================= */
  function settleOf(no) {
    if (!SETTLE[no]) SETTLE[no] = { mode: '套餐', gross: 0, discount: 10, paid: 0, done: false, rows: [] };
    return SETTLE[no];
  }
  function rowsFor(no, mode) {
    if (mode === '人员') {
      return [
        { k: '张三（男 40）', n: 1, p: 480, a: 480 }, { k: '李四（女 33）', n: 1, p: 520, a: 520 },
        { k: '王五（男 45）', n: 1, p: 360, a: 360 }, { k: '孙七（男 52）', n: 1, p: 480, a: 480 },
        { k: '…… 合计 199 人', n: 195, p: 481.6, a: 93920 }
      ];
    }
    if (mode === '项目') {
      return [
        { k: '高知体检生化（ZH000124）', n: 199, p: 149, a: 29651 },
        { k: '血常规（ZH000087）', n: 199, p: 15, a: 2985 },
        { k: '甲状腺彩超（ZH000512）', n: 120, p: 120, a: 14400 },
        { k: 'TCT（ZH000433）', n: 60, p: 160, a: 9600 },
        { k: '宫颈刮片（ZH000399）', n: 60, p: 55, a: 3300 }
      ];
    }
    return [
      { k: '优选中青年套餐（男）', n: 120, p: 480, a: 57600 },
      { k: '优选中青年套餐（女）', n: 60, p: 520, a: 31200 },
      { k: '噪声岗职业健康套餐', n: 19, p: 360, a: 6840 }
    ];
  }
  function settleForm(no, preset) {
    no = no || 'HT260003';
    var s = settleOf(no);
    var mode = preset || (s.mode === '按人员' ? '人员' : s.mode === '按项目' || s.mode === '项目' ? '项目' : '套餐');
    function render() {
      var rows = rowsFor(no, mode);
      var gross = rows.reduce(function (a, r) { return a + r.a; }, 0);
      var real = Math.round(gross * (s.discount / 10) * 100) / 100;
      return '<div class="uo-modes" id="uoModes">'
        + ['套餐', '人员', '项目'].map(function (m) {
          var label = m === '套餐' ? '按套餐结算' : m === '人员' ? '按人员结算' : '按项目结算';
          var hint = m === '套餐' ? '套餐 × 人数' : m === '人员' ? '逐人体检项目合计' : '项目 × 数量单价';
          return '<button class="' + (m === mode ? 'on' : '') + '" data-m="' + m + '">' + label + '<small>' + hint + '</small></button>';
        }).join('') + '</div>'
        + '<div class="uo-kv"><div><div class="k">应收</div><div class="v" id="uoGross">' + money(real) + '</div></div>'
        + '<div><div class="k">已收</div><div class="v" style="color:#0F766E">' + money(s.paid) + '</div></div>'
        + '<div><div class="k">待收</div><div class="v" style="color:#B4453A">' + money(Math.max(0, real - s.paid)) + '</div></div></div>'
        + '<div style="display:flex;align-items:center;gap:8px;margin-bottom:8px"><b style="font-size:12.5px">结算明细</b>'
        + '<span class="uo-badge">合同 ' + no + '</span><span class="uo-badge">折扣 ' + s.discount + ' 折</span>'
        + '<span class="uo-badge ' + (s.done ? 'ok' : 'warn') + '">' + (s.done ? '已结算 ' + s.date : '未结算') + '</span>'
        + '<span style="flex:1"></span><span style="font-size:11.5px;color:#8A9CAB">应收 ' + money(real) + ' 元</span></div>'
        + '<table class="uo-tbl" id="uoSettleTbl"><thead><tr><th>计费项</th><th class="num">数量/人数</th><th class="num">单价</th><th class="num">金额</th></tr></thead><tbody>'
        + rows.map(function (r) {
          return '<tr><td><b>' + r.k + '</b></td><td class="num">' + r.n + '</td><td class="num">' + money(r.p) + '</td><td class="num"><b>' + money(r.a) + '</b></td></tr>';
        }).join('')
        + '</tbody></table>'
        + '<div class="uo-tip">按人员结算用于个人自付/代付口径；按项目结算用于按实际发生项目计费（体检中加减项目后重算）。</div>';
    }
    openModal({
      title: s.done ? '合同结算（已结算）' : '合同结算',
      sub: 'HT260003 · 测试单位2 2026 年度职工体检33',
      wide: true,
      body: '<div id="uoSettleBody">' + render() + '</div>',
      foot: '<button class="uo-btn" data-act="pay">收款登记</button>'
        + '<button class="uo-btn" data-act="bill">生成结算单</button>'
        + '<button class="uo-btn dg" data-act="un">反结算</button>'
        + '<span class="sp"></span><button class="uo-btn" data-close="1">关闭</button>'
        + '<button class="uo-btn pri" data-act="ok">确认结算</button>',
      onMount: function (m) {
        function bindModes() {
          m.querySelectorAll('#uoModes button').forEach(function (b) {
            b.onclick = function () { mode = b.getAttribute('data-m'); m.querySelector('#uoSettleBody').innerHTML = render(); bindModes(); };
          });
        }
        bindModes();
        m.querySelector('[data-act="ok"]').onclick = function () {
          var rows = rowsFor(no, mode);
          var gross = Math.round(rows.reduce(function (a, r) { return a + r.a; }, 0) * (s.discount / 10) * 100) / 100;
          s.mode = mode; s.gross = gross; s.paid = gross; s.done = true; s.date = '2026-12-26'; s.no = 'JS20261226001'; s.rows = rows;
          closeModal(); toast('结算完成：应收 ' + money(gross) + '，已写回合同'); refreshStatus(true);
        };
        m.querySelector('[data-act="un"]').onclick = function () { closeModal(); unSettle(no); };
        m.querySelector('[data-act="pay"]').onclick = function () { closeModal(); payForm(no); };
        m.querySelector('[data-act="bill"]').onclick = function () { toast('结算单已生成（随导检单一起打印，不单独预览）'); };
      }
    });
  }
  function unSettle(no) {
    no = no || 'HT260003';
    var s = settleOf(no);
    if (!s.done) { toast('该合同还没有结算记录，无需反结算'); return; }
    openModal({
      title: '反结算',
      sub: 'HT260003',
      body: '<div style="font-size:13px;line-height:1.8">确认对合同 <b>HT260003</b> 反结算吗？</div>'
        + '<div class="uo-tip">反结算会撤销结算单 <b>' + (s.no || '—') + '</b> 与对应的收款登记（' + money(s.paid) + '），合同回到「未结算」，已收金额清零。<b>已出报告的人员不受影响。</b></div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button><button class="uo-btn dg" data-act="ok">确认反结算</button>',
      onMount: function (m) {
        m.querySelector('[data-act="ok"]').onclick = function () {
          s.done = false; s.paid = 0; s.no = ''; s.date = '';
          closeModal(); toast('已反结算：合同 HT260003 回到未结算'); refreshStatus(true);
        };
      }
    });
  }
  function payForm(no) {
    openModal({
      title: '收款登记',
      sub: 'HT260003 · 待收 ' + money(Math.max(0, (settleOf(no || 'HT260003').gross || 95640) - settleOf(no || 'HT260003').paid)),
      body: '<div class="uo-grid">'
        + field('收款日期', '2026-12-26')
        + field('收款金额', '')
        + selectField('收款方式', '对公转账', ['对公转账', '现金', '微信', '支付宝', 'POS 刷卡'])
        + field('收款账号', '', { ph: '选填' })
        + field('备注', '', { full: true, area: true, ph: '如：第二笔结算' })
        + '</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button><button class="uo-btn pri" data-act="ok">登记收款</button>',
      onMount: function (m) {
        m.querySelector('[data-act="ok"]').onclick = function () {
          var amt = Number(m.querySelectorAll('.uo-fl input')[1].value) || 0;
          if (!amt) { toast('请填写收款金额'); return; }
          settleOf(no || 'HT260003').paid += amt;
          closeModal(); toast('收款已登记：' + money(amt)); refreshStatus(true);
        };
      }
    });
  }

  /* ================= 底部状态条（结算状态可见） ================= */
  var statusEl = null, statusTimer = null;
  function refreshStatus(show) {
    var s = settleOf('HT260003');
    if (!statusEl) { statusEl = document.createElement('div'); statusEl.className = 'uo-status'; document.body.appendChild(statusEl); }
    statusEl.innerHTML = '<span class="opt">合同</span><b>HT260003</b>'
      + '<span class="uo-badge ' + (s.done ? 'ok' : 'warn') + '" style="background:' + (s.done ? '#123F38' : '#4A2320') + ';color:' + (s.done ? '#5FD3B8' : '#F2A79C') + '">' + (s.done ? '已结算' : '未结算') + '</b>'
      + '<span class="opt">按' + (s.mode || '套餐') + '</span>'
      + '<span>应收 <b>' + money(s.gross || 95640) + '</b></span>'
      + '<span style="color:#5FD3B8">已收 ' + money(s.paid) + '</span>'
      + '<span class="opt">单位 2 · 合同 2 · 名单 199 · 套餐 3</span>'
      + '<button data-act="open" style="border:0;background:#0F766E;color:#fff;font:inherit;font-size:11px;padding:4px 9px;border-radius:5px;cursor:pointer">打开结算</button>'
      + '<button class="uo-x" data-act="close">✕</button>';
    statusEl.querySelector('[data-act="open"]').onclick = function () { settleForm('HT260003'); };
    statusEl.querySelector('[data-act="close"]').onclick = function () { statusEl.classList.remove('on'); };
    if (show) {
      statusEl.classList.add('on');
      clearTimeout(statusTimer);
      statusTimer = setTimeout(function () { statusEl.classList.remove('on'); }, 7000);
    }
  }

  /* ================= 动作条注入 ================= */
  function detectKind(t) {
    t = t.replace(/\s+/g, '');
    if (/结算|计费|收款/.test(t)) return 'settle';
    if (/套餐明细|组合明细/.test(t)) return 'pkgitem';
    if (/套餐/.test(t)) return 'pkg';
    if (/合同/.test(t)) return 'contract';
    if (/导入|名单|核对预览|上传/.test(t)) return 'import';
    if (/单位信息|单位档案|基础档案|单位登记|登记单位/.test(t)) return 'reg';
    return null;
  }
  function barFor(kind) {
    var bar = document.createElement('div');
    bar.className = 'uo-bar';
    var html = '';
    if (kind === 'reg') {
      html = '<span class="lb">单位档案</span>'
        + '<button data-uops="unit-new" class="pri">＋ 新增单位</button>'
        + '<button data-uops="unit-edit">修改单位</button>'
        + '<button data-uops="unit-del" class="dg">删除单位</button>';
    } else if (kind === 'contract') {
      html = '<span class="lb">单位合同</span>'
        + '<button data-uops="c-new" class="pri">＋ 新增合同</button>'
        + '<button data-uops="c-edit">修改合同</button>'
        + '<button data-uops="c-del" class="dg">删除合同</button>';
    } else if (kind === 'import') {
      html = '<span class="lb">名单</span>'
        + '<button data-uops="p-new" class="pri">＋ 新增人员</button>'
        + '<button data-uops="p-edit">修改人员</button>'
        + '<button data-uops="p-del" class="dg">删除人员</button>'
        + '<button data-uops="map">字段映射</button>'
        + '<button data-uops="imp">开始导入</button>';
    } else if (kind === 'pkg') {
      html = '<span class="lb">单位套餐</span>'
        + '<button data-uops="k-new" class="pri">＋ 新增套餐</button>'
        + '<button data-uops="k-edit">修改套餐</button>'
        + '<button data-uops="k-del" class="dg">删除套餐</button>'
        + '<button data-uops="k-assign">套餐分配</button>';
    } else if (kind === 'pkgitem') {
      html = '<span class="lb">组合明细</span>'
        + '<button data-uops="k-pick" class="pri">＋ 选择组合项目</button>'
        + '<button data-uops="k-item-del" class="dg">移除明细</button>';
    } else if (kind === 'settle') {
      html = '<span class="lb">结算</span>'
        + '<button data-uops="s-m-pkg">按套餐</button>'
        + '<button data-uops="s-m-per">按人员</button>'
        + '<button data-uops="s-m-item">按项目</button>'
        + '<button data-uops="s-do" class="pri">结算</button>'
        + '<button data-uops="s-un" class="dg">反结算</button>'
        + '<button data-uops="s-pay">收款登记</button>'
        + '<button data-uops="s-bill">生成结算单</button>';
    }
    bar.innerHTML = html;
    return bar;
  }
  var injected = {};
  function injectBars() {
    var heads = document.querySelectorAll('h1,h2,h3,h4');
    var cand = {};
    for (var i = 0; i < heads.length; i++) {
      var h = heads[i];
      if (h.closest('.uo-box') || h.closest('.uo-bar')) continue;
      var kind = detectKind(h.textContent || '');
      if (!kind) continue;
      if (injected[kind] && injected[kind].isConnected) continue;
      var box = h.parentElement;
      if (!box || box.getAttribute('data-uobar')) continue;
      var r = box.getBoundingClientRect();
      if (r.width < 260 || r.height < 110) continue;
      var area = r.width * r.height;
      cand[kind] = cand[kind] || [];
      cand[kind].push({ box: box, area: area });
    }
    Object.keys(cand).forEach(function (kind) {
      cand[kind].sort(function (a, b) { return b.area - a.area; });
      cand[kind].slice(0, 1).forEach(function (it) {
        it.box.setAttribute('data-uobar', kind);
        it.box.appendChild(barFor(kind));
        injected[kind] = it.box;
      });
    });
  }

  /* ================= 常驻操作台（任何版、任何视图都能增删改与结算） ================= */
  var ACT = {
    'unit-new': function () { unitForm('new'); },
    'unit-edit': function () { unitForm('edit', currentUnit()); },
    'unit-del': function () { delConfirm('单位', currentUnit().name); },
    'c-new': function () { contractForm('new', null, currentUnit().name); },
    'c-edit': function () { contractForm('edit', DB.contracts[0], currentUnit().name); },
    'c-del': function () { delConfirm('合同', DB.contracts[0].name); },
    'p-new': function () { personForm('new'); },
    'p-edit': function () { personForm('edit', DB.people[0]); },
    'p-del': function () { delConfirm('人员', '赵六'); },
    'p-map': function () { toast('字段映射：可增删映射行，保存后沿用'); },
    'p-imp': function () { importConfirm(); },
    'k-new': function () { pkgForm('new'); },
    'k-edit': function () { pkgForm('edit', pickFromPage()); },
    'k-del': function () { delConfirm('套餐', pickFromPage().name); },
    'k-assign': function () { assignPkg(); },
    'k-pick': function () { comboPick(DB.items.slice(0, 3), function () { toast('套餐明细已更新'); }); },
    'k-item-del': function () { delConfirm('组合明细', '高知体检生化'); },
    's-cmp': function () { settleForm('HT260003', '套餐'); },
    's-cper': function () { settleForm('HT260003', '人员'); },
    's-citem': function () { settleForm('HT260003', '项目'); },
    's-do': function () { settleForm('HT260003'); },
    's-un': function () { unSettle('HT260003'); },
    's-pay': function () { payForm('HT260003'); },
    's-bill': function () { toast('结算单已生成（随导检单一起打印）'); }
  };

  function buildDesk() {
    var desk = document.createElement('div');
    desk.className = 'uo-desk mini';
    desk.innerHTML = '<div class="dh"><b>⚙ 操作台</b><span>增删改 · 五种结算 ›</span></div>'
      + '<div class="db">'
      + '<div class="gr"><div class="t">单位档案</div><div class="bs">'
      + '<button class="pri" data-k="unit-new">＋新增单位</button><button data-k="unit-edit">修改单位</button>'
      + '<button class="dg" data-k="unit-del">删除单位</button></div></div>'
      + '<div class="gr"><div class="t">单位合同</div><div class="bs">'
      + '<button class="pri" data-k="c-new">＋新增合同</button><button data-k="c-edit">修改合同</button>'
      + '<button class="dg" data-k="c-del">删除合同</button></div></div>'
      + '<div class="gr"><div class="t">单位人员导入</div><div class="bs">'
      + '<button class="pri" data-k="p-new">＋新增人员</button><button data-k="p-edit">修改人员</button>'
      + '<button class="dg" data-k="p-del">删除人员</button><button data-k="p-imp">开始导入</button></div></div>'
      + '<div class="gr"><div class="t">单位套餐</div><div class="bs">'
      + '<button class="pri" data-k="k-new">＋新增套餐</button><button data-k="k-edit">修改套餐</button>'
      + '<button class="dg" data-k="k-del">删除套餐</button><button data-k="k-assign">套餐分配</button></div></div>'
      + '<div class="gr"><div class="t">单位结算</div><div class="bs">'
      + '<button data-k="s-cmp">按套餐</button><button data-k="s-cper">按人员</button>'
      + '<button data-k="s-citem">按项目</button><button class="pri" data-k="s-do">结算</button>'
      + '<button class="dg" data-k="s-un">反结算</button><button data-k="s-pay">收款登记</button>'
      + '<button data-k="s-bill">生成结算单</button></div></div>'
      + '</div>';
    document.body.appendChild(desk);
    desk.querySelector('.dh').onclick = function () { desk.classList.toggle('mini'); };
    desk.querySelectorAll('[data-k]').forEach(function (b) {
      b.onclick = function (e) {
        e.preventDefault(); e.stopPropagation();
        var f = ACT[b.getAttribute('data-k')];
        if (f) f();
      };
    });
  }

  /* 按已有按钮锚定动作条：让每一版界面里都能就地看到 新增/修改/删除 */
  var ANCHORS = [
    { kind: 'reg', texts: ['＋新增单位', '＋ 新增单位', '＋新建单位', '新建单位', '＋新增合作单位', '新建合作单位'] },
    { kind: 'contract', texts: ['＋新增合同', '＋ 新增合同', '＋合同', '新增合同'] },
    { kind: 'import', texts: ['开始导入', '导入名单', '导入人员名单', '上传名单', '下载模板'] },
    { kind: 'pkg', texts: ['＋新增套餐', '＋ 新增套餐', '＋选择组合', '＋ 选择组合项目', '选择组合项目', '批量分配', '套餐分配'] },
    { kind: 'settle', texts: ['生成结算单', '收款', '确认结算'] }
  ];
  function blockOf(el) {
    var vw = window.innerWidth, vh = window.innerHeight;
    var n = el, i = 0;
    while (n && n.parentElement && i < 4) {
      n = n.parentElement;
      i++;
      if (n.tagName !== 'DIV' && n.tagName !== 'SECTION') continue;
      var r = n.getBoundingClientRect();
      if (r.width > vw * 0.92 || r.height > vh * 0.55) continue;
      if (r.width < 280 || r.height < 50) continue;
      return n;
    }
    return null;
  }
  function anchorBars() {
    var btns = document.querySelectorAll('button,a');
    var done = {};
    document.querySelectorAll('.uo-bar').forEach(function (b) {
      var t = b.textContent;
      if (t.indexOf('新增单位') >= 0) done.reg = 1;
      if (t.indexOf('新增合同') >= 0) done.contract = 1;
      if (t.indexOf('新增人员') >= 0) done.import = 1;
      if (t.indexOf('新增套餐') >= 0) done.pkg = 1;
      if (t.indexOf('反结算') >= 0) done.settle = 1;
    });
    for (var i = 0; i < btns.length; i++) {
      var b = btns[i];
      if (b.closest('.uo-box') || b.closest('.uo-bar') || b.closest('.uo-desk')) continue;
      var t = (b.textContent || '').replace(/\s+/g, '');
      for (var j = 0; j < ANCHORS.length; j++) {
        var A = ANCHORS[j];
        if (A.texts.indexOf(t) < 0) continue;
        if (done[A.kind]) break;
        var blk = blockOf(b);
        if (!blk || blk.querySelector('.uo-bar')) continue;
        if (blk.getAttribute('data-uobar')) continue;
        blk.setAttribute('data-uobar', 'anc-' + A.kind);
        var bar = barFor(A.kind);
        bar.style.marginTop = '8px';
        blk.appendChild(bar);
        done[A.kind] = 1;
        break;
      }
    }
  }

  /* ================= 点击处理 ================= */
  function findRowName(el) {
    var row = el.closest('tr,.uc,.li,.item,.pkg,.pkgrow,.fc,.col,.blk,.box,.card');
    if (!row) return '';
    var t = (row.textContent || '').replace(/\s+/g, ' ').trim();
    var m = t.match(/测试单位\d|HT\d{6}|DT\d{6}|[\u4e00-\u9fa5]{2,4}套餐[^ ]{0,8}|ZH\d{6}/);
    return m ? m[0] : t.slice(0, 12);
  }
  function currentUnit() {
    var t = (document.body.innerText || '');
    var m = t.match(/测试单位\d/);
    return DB.units.filter(function (u) { return u.name === (m ? m[0] : ''); })[0] || DB.units[0];
  }
  function pickFromPage() {
    // 从页面里找「选中/高亮」的套餐或单位名，找不到用第一个
    var on = document.querySelector('.pkg.on,.uc.on,.li.on,.row.on');
    if (on) {
      var nm = (on.textContent || '').match(/[^\s]{2,14}套餐[^\s]{0,6}/);
      if (nm) {
        var hit = DB.pkgs.filter(function (p) { return p.name === nm[0] || nm[0].indexOf(p.name) >= 0; })[0];
        if (hit) return hit;
      }
    }
    return DB.pkgs[0];
  }

  /* 导入确认 */
  function importConfirm() {
    openModal({
      title: '导入人员名单',
      sub: '46 行 · 45 行通过 · 1 行错误',
      body: '<div style="font-size:13px;line-height:1.8">名单将追加到合同 <b>HT260003</b>（测试单位2 2026 年度职工体检33），导入后即时刷新人员列表与合同人数。</div>'
        + '<div class="uo-tip">1 行身份证号缺失会被跳过；补录后再次导入只补该行。</div>',
      foot: '<span class="sp"></span><button class="uo-btn" data-close="1">取消</button>'
        + '<button class="uo-btn pri" data-act="ok">开始导入（45 行）</button>',
      onMount: function (m) {
        m.querySelector('[data-act="ok"]').onclick = function () {
          closeModal(); toast('已导入 45 行，跳过 1 行错误'); refreshStatus(true);
        };
      }
    });
  }

  // 关键字兜底：把原型里 toast('...') 的占位按钮也接到真实弹窗
  var TEXT_RULES = [
    { re: /^(＋ ?)?新增单位$|^新建单位$|^＋? ?新建合作单位$/, fn: function () { unitForm('new'); } },
    { re: /^编辑单位$|^修改单位$/, fn: function () { unitForm('edit', currentUnit()); } },
    { re: /^(＋ ?)?新增合同$|^＋合同$|^合同套餐$/, fn: function () { contractForm('new', null, currentUnit().name); } },
    { re: /^修改合同$/, fn: function () { contractForm('edit', DB.contracts[0], currentUnit().name); } },
    { re: /^(＋ ?)?新增套餐$|^新建套餐$/, fn: function () { pkgForm('new'); } },
    { re: /^编辑套餐$|^编辑 ?[^\s]{2,14}套餐[^\s]{0,6}$/, fn: function () { pkgForm('edit', pickFromPage()); } },
    { re: /^(＋ ?)?选择组合项目$|^选择组合$|^＋ ?选择组合$/, fn: function () { comboPick(DB.items.slice(0, 3), function () { toast('套餐明细已更新'); }); } },
    { re: /^套餐分配$|^分配$|^批量分配$|^去分配套餐$/, fn: assignPkg },
    { re: /^收款登记$|^收款$/, fn: function () { payForm('HT260003'); } },
    { re: /^生成结算单$|^结算单$/, fn: function () { toast('结算单已生成（随导检单一起打印）'); } },
    { re: /^确认结算$|^确认结算并写回合同$|^确认$/, fn: function () { settleForm('HT260003'); } },
    { re: /^反结算$/, fn: function () { unSettle('HT260003'); } },
    { re: /^按套餐$|^按套餐结算$/, fn: function () { settleForm('HT260003', '套餐'); } },
    { re: /^按人员$|^按人员结算$/, fn: function () { settleForm('HT260003', '人员'); } },
    { re: /^按项目$|^按项目结算$|^改为按项目$|^切换为按项目结算$|^切换按项目结算$/, fn: function () { settleForm('HT260003', '项目'); } },
    { re: /^开始导入.*$|^导入并继续.*$/, fn: importConfirm },
    { re: /^字段映射$/, fn: function () { toast('字段映射：可增删映射行，保存后下次沿用'); } },
    { re: /^删除合同$/, fn: function () { delConfirm('合同', DB.contracts[0].name); } },
    { re: /^删除套餐$/, fn: function () { delConfirm('套餐', pickFromPage().name); } },
    { re: /^删除单位$/, fn: function () { delConfirm('单位', currentUnit().name); } },
    { re: /^移除$|^移除明细$|^删除人员$|^删除$/, fn: function (el) {
        var t = el.textContent.trim();
        if (t.indexOf('人员') >= 0) return delConfirm('人员', '赵六');
        if (t.indexOf('明细') >= 0) return delConfirm('组合明细', '高知体检生化');
        var row = el.closest('tr');
        if (row && /HT\d{6}/.test(row.textContent)) return delConfirm('合同', (row.textContent.match(/HT\d{6}/) || [''])[0]);
        if (row && /ZH\d{6}/.test(row.textContent)) return delConfirm('组合明细', (row.textContent.match(/ZH\d{6}/) || [''])[0]);
        delConfirm('套餐', pickFromPage().name);
      } },
    { re: /^修改人员$|^新增人员.*$/, fn: function (el) { personForm(el.textContent.indexOf('新增') >= 0 ? 'new' : 'edit', DB.people[0]); } }
  ];

  document.addEventListener('click', function (e) {
    var el = e.target.closest ? e.target.closest('button,[data-uops]') : null;
    if (!el) return;
    if (el.closest('.uo-box')) return;

    var code = el.getAttribute && el.getAttribute('data-uops');
    if (code) {
      e.preventDefault(); e.stopPropagation();
      var map = {
        'unit-new': ACT['unit-new'], 'unit-edit': ACT['unit-edit'], 'unit-del': ACT['unit-del'],
        'c-new': ACT['c-new'], 'c-edit': ACT['c-edit'], 'c-del': ACT['c-del'],
        'p-new': ACT['p-new'], 'p-edit': ACT['p-edit'], 'p-del': ACT['p-del'],
        'map': ACT['p-map'], 'imp': ACT['p-imp'],
        'k-new': ACT['k-new'], 'k-edit': ACT['k-edit'], 'k-del': ACT['k-del'],
        'k-assign': ACT['k-assign'], 'k-pick': ACT['k-pick'], 'k-item-del': ACT['k-item-del'],
        's-m-pkg': ACT['s-cmp'], 's-m-per': ACT['s-cper'], 's-m-item': ACT['s-citem'],
        's-do': ACT['s-do'], 's-un': ACT['s-un'], 's-pay': ACT['s-pay'], 's-bill': ACT['s-bill']
      };
      if (map[code]) map[code]();
      return;
    }

    var txt = (el.textContent || '').replace(/\s+/g, ' ').trim();
    if (!txt || txt.length > 18) return;
    for (var i = 0; i < TEXT_RULES.length; i++) {
      if (TEXT_RULES[i].re.test(txt)) {
        e.preventDefault(); e.stopPropagation();
        TEXT_RULES[i].fn(el);
        return;
      }
    }
  }, true);

  /* ================= 启动：注入动作条 + 状态条 ================= */
  function boot() {
    injectBars();
    anchorBars();
    refreshStatus(false);
    buildDesk();
    var mo = new MutationObserver(function () { setTimeout(function () { injectBars(); anchorBars(); }, 60); });
    mo.observe(document.body, { childList: true, subtree: true });
    setTimeout(function () { injectBars(); anchorBars(); }, 300);
    setTimeout(function () { injectBars(); anchorBars(); }, 1200);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();

  window.UOPS = {
    unit: unitForm, contract: contractForm, person: personForm, pkg: pkgForm,
    combo: comboPick, assign: assignPkg, settle: settleForm, unsettle: unSettle, pay: payForm,
    del: delConfirm, toast: toast
  };
})();
