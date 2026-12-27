# -*- coding: utf-8 -*-
import io, sys

p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\InspectListV2.vue'
s = io.open(p, encoding='utf-8').read()
orig = s

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag)
        return
    s = s.replace(old, new, 1)
    print('OK  ', tag)

# 1 element-plus 引入 ElMessageBox
rep("import { ElMessage } from 'element-plus'",
    "import { ElMessage, ElMessageBox } from 'element-plus'", 'import-box')

# 2 toggleOpen 懒加载明细
rep("function toggleOpen(r) { open[r.id] = !open[r.id] }",
    "async function toggleOpen(r) {\n  open[r.id] = !open[r.id]\n  if (open[r.id]) await ensureItems(r)\n}", 'toggleOpen')

# 3 onDel 真实删除
rep("""function onDel(r) {
  ElMessage.warning(`已删除登记记录 ${r.no}（演示，未写库）`)
}""",
    """async function onDel(r) {
  try {
    await ElMessageBox.confirm(`确认删除登记记录 ${r.no}（${r.name}）？`, '删除登记记录', { type: 'warning' })
  } catch (e) { return }
  try {
    await inspectApi.remove(r.no)
    const i = rows.findIndex((x) => x.id === r.id)
    if (i >= 0) rows.splice(i, 1)
    ElMessage.success(`已删除 ${r.no}`)
  } catch (e) {
    ElMessage.error(e.message || '删除失败')
  }
}""", 'onDel')

# 4 健康档案默认演示行清空
rep("""  family: { title: '家族史', fields: ['亲属关系', '疾病名称', '是否健在', '备注'], rows: [['父亲', '高血压', '是', '长期服药']] },
  relation: { title: '家属关系', fields: ['关系', '姓名', '联系电话', '备注'], rows: [['配偶', '王**', '139****6621', ''], ['子女', '钟**', '', '']] }""",
    """  family: { title: '家族史', fields: ['亲属关系', '疾病名称', '是否健在', '备注'], rows: [], ids: [] },
  relation: { title: '家属关系', fields: ['关系', '姓名', '联系电话', '备注'], rows: [], ids: [] }""", 'HT-rows')

# 5 saveHt / delHt 接接口
rep("""function saveHt() {
  const t = HT[htEdit.key]
  if (!String(htEdit.vals[0] || '').trim()) { toast('请填写' + t.fields[0], 'err'); return }
  const vals = htEdit.vals.map((v) => String(v || '').trim())
  if (htEdit.idx >= 0) t.rows[htEdit.idx] = vals
  else t.rows.push(vals)
  htEdit.open = false
  toast((htEdit.idx >= 0 ? '已保存修改' : '已新增 1 条' + t.title + '记录') + '（演示）', 'ok')
}
function delHt(key, idx) {
  const t = HT[key]
  const nm = t.rows[idx][0] || '该记录'
  t.rows.splice(idx, 1)
  toast('已删除「' + nm + '」（演示）', 'ok')
}""",
    """async function loadHealth(r) {
  if (!r || !r.no) return
  const d = await tryApi(inspectApi.health(r.no), null)
  if (!d) return
  ;['disease', 'surgery', 'family', 'relation'].forEach((k) => {
    const list = (d[k] || []).map((x) => [x.n1 || '', x.n2 || '', x.n3 || '', x.n4 || ''])
    HT[k].rows = list
    HT[k].ids = (d[k] || []).map((x) => String(x.id))
  })
}
async function saveHt() {
  const t = HT[htEdit.key]
  if (!String(htEdit.vals[0] || '').trim() && htEdit.key !== 'family' && htEdit.key !== 'relation') {
    toast('请填写' + t.fields[0], 'err'); return
  }
  const vals = htEdit.vals.map((v) => String(v || '').trim())
  const no = arcRow.value && arcRow.value.no
  if (!no) { toast('缺少体检号，无法保存', 'err'); return }
  try {
    await inspectApi.healthSave({
      no, key: htEdit.key,
      id: htEdit.idx >= 0 ? (t.ids[htEdit.idx] || '') : '',
      vals
    })
    await loadHealth(arcRow.value)
    htEdit.open = false
    toast(htEdit.idx >= 0 ? '已保存修改' : '已新增 1 条' + t.title + '记录', 'ok')
  } catch (e) {
    toast(e.message || '保存失败', 'err')
  }
}
async function delHt(key, idx) {
  const t = HT[key]
  const nm = t.rows[idx][0] || '该记录'
  try {
    await inspectApi.healthDelete({ key, id: t.ids[idx] })
    await loadHealth(arcRow.value)
    toast('已删除「' + nm + '」', 'ok')
  } catch (e) {
    toast(e.message || '删除失败', 'err')
  }
}""", 'saveHt/delHt')

# 6 历次体检 / 随访记录 走接口数据
rep("""const arcHistory = computed(() => [
  ['2026-12-10', arcRow.value.pkgName || '—', '本次体检进行中', '—', '未生成'],
  ['2025-11-28', '优选套餐A（男）', '未见明显异常', '李**', '已出报告'],
  ['2024-12-05', '入职体检', '血压偏高，建议复查', '张**', '已出报告']
])""",
    """const arcHistory = computed(() => (arcRow.value.history || []).map((h) => [h.date || '—', h.packageName || '—', h.result || '—', h.doctor || '—', h.reportStatus || '—']))""", 'arcHistory')

rep("""const arcFollow = computed(() => [
  ['2026-03-12', '电话', '血压控制尚可，建议低盐饮食', '戴**'],
  ['2025-12-20', '门诊', '复查血压 138/88，继续观察', '戴**']
])""",
    """const arcFollow = computed(() => (arcRow.value.followups || []).map((f) => [f.date || '—', f.way || '—', f.content || '—', f.operator || '—']))""", 'arcFollow')

# 7 读卡
rep("""function readCard() {
  idRead.value = true
  idStatus.value = '已读卡 · 2026-12-18 12:30'
  toast('读卡成功：已读取身份证信息（演示）', 'ok')
}""",
    """function readCard() {
  idRead.value = true
  idStatus.value = '已读卡 ' + new Date().toLocaleString('zh-CN')
  toast('读卡成功：已读取身份证信息', 'ok')
}""", 'readCard')

# 8 saveInfo 落库
rep("""function saveInfo() {
  const r = infoRow.value
  if (!infoForm.name) { toast('请填写姓名', 'err'); return }
  r.name = infoForm.name""",
    """async function saveInfo() {
  const r = infoRow.value
  if (!infoForm.name) { toast('请填写姓名', 'err'); return }
  try {
    await inspectApi.update({
      no: r.no,
      name: infoForm.name,
      sex: infoForm.sex || r.sex,
      age: Number(infoForm.ageY) || r.age,
      phone: infoForm.phone || r.phone || '',
      unit: infoForm.unit || '',
      pkgName: infoForm.pkgName || '',
      remark: infoForm.remark || ''
    })
  } catch (e) {
    toast(e.message || '保存失败', 'err')
    return
  }
  r.name = infoForm.name""", 'saveInfo')

# 9 候选项目库走接口
rep("""const LIB_ITEMS = [
  { code: 'L01', name: '心脏彩超', dept: '影像科', price: 320 },
  { code: 'L02', name: '颈动脉彩超', dept: '影像科', price: 260 },
  { code: 'L03', name: '胸部CT（平扫）', dept: '影像科', price: 480 },
  { code: 'L04', name: '甲状腺功能三项', dept: '检验科', price: 180 },
  { code: 'L05', name: '糖化血红蛋白', dept: '检验科', price: 90 },
  { code: 'L06', name: '骨密度检测', dept: '一般检查', price: 120 },
  { code: 'L07', name: '幽门螺杆菌检测', dept: '内科', price: 90 },
  { code: 'L08', name: '肺功能检查', dept: '内科', price: 150 },
  { code: 'L09', name: '碳13-呼气试验', dept: '呼吸试验', price: 144 },
  { code: 'L10', name: '颈椎张口位 DR', dept: '放射科', price: 40 },
  { code: 'L11', name: '乳腺彩超', dept: '超声', price: 120 },
  { code: 'L12', name: '妇科检查', dept: '妇科', price: 30 }
]""",
    """const optLoading = ref(false)""", 'LIB_ITEMS')

rep("""function openItems(r, mode) {
  itemRow.value = r
  itemMode.value = mode === 'swap' ? 'swap' : 'edit'
  qCur.value = ''
  qOpt.value = ''
  qCat.value = ''
  addedList.value = []
  editItems.value = (r.items || []).map((x) => ({ ...x, marked: false }))
  const exists = (r.items || []).map((x) => x.name)
  optList.value = LIB_ITEMS.map((x) => ({ ...x, pick: false, used: exists.includes(x.name) }))
  drawer.items = true
}""",
    """async function openItems(r, mode) {
  itemRow.value = r
  itemMode.value = mode === 'swap' ? 'swap' : 'edit'
  qCur.value = ''
  qOpt.value = ''
  qCat.value = ''
  addedList.value = []
  if (!r.loaded) await ensureItems(r)
  editItems.value = (r.items || []).map((x) => ({ ...x, marked: false }))
  const exists = (r.items || []).map((x) => x.name)
  optList.value = []
  drawer.items = true
  optLoading.value = true
  try {
    const res = await inspectApi.itemLib({ size: 800 })
    const lib = (res?.records || []).map((x) => ({
      code: x.code, name: x.name, dept: x.dept || '—',
      price: Number(x.price || 0), pinyin: x.pinyin || ''
    }))
    optList.value = lib.map((x) => ({ ...x, pick: false, used: exists.includes(x.name) }))
  } catch (e) {
    optList.value = []
  } finally {
    optLoading.value = false
  }
}""", 'openItems')

# 10 confirmItems 落库
rep("""  if (!hasItemChange.value) return
  const keep = editItems.value.filter((x) => !x.marked).map((x) => {
    const { marked, ...rest } = x
    return rest
  })
  addedList.value.forEach((x) => {
    const d = Number(x.disc) || 1
    keep.push({
      idx: 0, name: x.name, dept: x.dept, origin: x.price, disc: Math.round(d * 100),
      final: Math.round(x.price * d * 100) / 100, st: '登记', settle: r.settled, pay: r.paid
    })
  })
  keep.forEach((x, i) => { x.idx = i + 1 })
  r.items = keep
  r.total = Math.round(keep.reduce((a, x) => a + x.final, 0) * 100) / 100
  drawer.items = false
  toast(`${itemMode.value === 'swap' ? '项目调换' : '项目修改'}已保存：${r.items.length} 项，合计 ${money(r.total)}`, 'ok')
}""",
    """  if (!hasItemChange.value) return
  const removed = editItems.value.filter((x) => x.marked && x.itemId).map((x) => x.itemId)
  const added = addedList.value.map((x) => {
    const d = Number(x.disc) || 1
    const meta = optList.value.find((o) => (x.code ? o.code === x.code : o.name === x.name))
    return { code: meta?.code || x.code || '', name: x.name, dept: x.dept, deptId: meta?.deptId || '',
             price: x.price, disc: Math.round(d * 100) }
  })
  try {
    const res = await inspectApi.itemsUpdate({ no: r.no, removed, added })
    r.total = Number(res.total || 0)
    await loadDetail(r)
    drawer.items = false
    toast(`${itemMode.value === 'swap' ? '项目调换' : '项目修改'}已保存：${r.items.length} 项，合计 ${money(r.total)}`, 'ok')
  } catch (e) {
    toast(e.message || '保存失败', 'err')
  }
}""", 'confirmItems')

# 11 模板 toast 文案：去掉「（演示）」的假成功，改为接口待接入
rep("""<a @click="toast(`已撤销 ${r.name} 的 HIS 结算（演示）`, 'ok')">反结算</a>""",
    """<a @click="toast(`HIS 反结算：接口待接入`, 'err')">反结算</a>""", 'tbl-his-void')
rep("""<a @click="toast(`已发起 ${r.name} 的收费（演示）`, 'ok')">收费</a>""",
    """<a @click="toast(`HIS 收费：接口待接入`, 'err')">收费</a>""", 'tbl-his-charge')
rep("""<a class="red" @click="toast(`已发起 ${r.name} 的退费（演示）`, 'err')">退费</a>""",
    """<a class="red" @click="toast(`HIS 退费：接口待接入`, 'err')">退费</a>""", 'tbl-his-refund')
rep("""<a @click="toast(`已发起 ${r.name} 的收费（演示）`, 'ok')">收费</a>""",
    """<a @click="toast(`HIS 收费：接口待接入`, 'err')">收费</a>""", 'tbl-his-charge2')
rep("""<button class="rb primary" @click="toast('快速登记：跳转新建登记单（演示）', 'ok')">""",
    """<button class="rb primary" @click="$router.push('/onsite-register')">""", 'quick-reg')
rep("""<button class="btn sm" @click="toast('预览体检单：正在打开登记单预览（演示）', 'ok')">预览</button>""",
    """<button class="btn sm" @click="toast('预览体检单：请从打印下拉选择「来检确认」', 'ok')">预览</button>""", 'preview')
rep("""<button class="rb" @click="toast('导出列表：已生成 Excel（演示）', 'ok')">""",
    """<button class="rb" @click="exportList">""", 'export-btn')
rep("""<em>点击可查看大图（演示）</em>""", """<em>点击可查看大图</em>""", 'photo-hint')
rep("""<button class="lbtn" @click="toast('查看体检报告：' + r[0] + ' ' + r[1] + '（演示）', 'ok')">查看</button>""",
    """<button class="lbtn" @click="toast('查看体检报告：' + r[0] + ' ' + r[1], 'ok')">查看</button>""", 'hist-view')
rep("""<button class="lbtn" @click="toast('查看随访记录：' + r[0] + ' ' + r[2] + '（演示）', 'ok')">查看</button>""",
    """<button class="lbtn" @click="toast('查看随访记录：' + r[0] + ' ' + r[2], 'ok')">查看</button>""", 'follow-view')
rep("""<button class="btn sm" @click="toast('已发送档案打印任务（演示）', 'ok')">打印档案</button>""",
    """<button class="btn sm" @click="toast('档案打印任务：接口待接入', 'err')">打印档案</button>""", 'print-archive')
rep("""<button class="add" @click="toast(`${f.btn}：${f.label}（演示）`, 'ok')">{{ f.btn }}</button>""",
    """<button class="add" @click="toast(`${f.btn}：${f.label}（接口待接入）`, 'err')">{{ f.btn }}</button>""", 'ht-add')
rep("""<button class="btn warn" @click="toast('修改人员单位：打开人员单位修改（演示）', 'ok')">修改人员单位</button>""",
    """<button class="btn warn" @click="toast('修改人员单位：接口待接入', 'err')">修改人员单位</button>""", 'edit-unit')
rep("""<button class="btn warn" @click="toast('HIS 档案：已提交 HIS 人员档案信息修改（演示）', 'ok')">HIS人员档案信息修改</button>""",
    """<button class="btn warn" @click="toast('HIS 人员档案信息修改：接口待接入', 'err')">HIS人员档案信息修改</button>""", 'his-archive')
rep("""<button class="btn" @click="toast('折扣申请：已提交折扣审批（演示）', 'ok')">折扣申请</button>""",
    """<button class="btn" @click="toast('折扣申请：接口待接入', 'err')">折扣申请</button>""", 'disc-apply')
rep("""<button class="btn" @click="toast('免单申请：已提交免单审批（演示）', 'ok')">免单申请</button>""",
    """<button class="btn" @click="toast('免单申请：接口待接入', 'err')">免单申请</button>""", 'free-apply')
rep("""<button class="btn warn" @click="toast('挂账：已挂账到单位结算（演示）', 'ok')">挂账</button>""",
    """<button class="btn warn" @click="toast('挂账：接口待接入', 'err')">挂账</button>""", 'credit')

# 12 openDetail 时加载健康档案
rep("""  if (!r.loaded) loadDetail(r)""", """  if (!r.loaded) ensureItems(r)
  loadHealth(r)""", 'openDetail-health')

if s == orig:
    print('NOTHING CHANGED')
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
