# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\InspectListV2.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

# 1 openDetail: 取明细 + 健康档案
rep("""function openDetail(r) {
  arcRow.value = r
  drawer.detail = true
  arcNav.value = 's-base'
  nextTick(() => { if (arcBody.value) arcBody.value.scrollTop = 0 })
}""",
    """async function openDetail(r) {
  arcRow.value = r
  drawer.detail = true
  arcNav.value = 's-base'
  await ensureItems(r)
  await loadHealth(r)
  nextTick(() => { if (arcBody.value) arcBody.value.scrollTop = 0 })
}""", 'openDetail')

# 2 openPay 前确保明细
rep("""function openPay(r) {
  payRow.value = r""",
    """async function openPay(r) {
  if (!r.loaded) await ensureItems(r)
  payRow.value = r""", 'openPay')

# 3 openInfo 前确保明细
rep("""function openInfo(r) {
  infoRow.value = r""",
    """async function openInfo(r) {
  if (!r.loaded) await ensureItems(r)
  infoRow.value = r""", 'openInfo')

# 4 导出列表：真实导出当前筛选结果 CSV（无后端导出接口）
rep("""function doPrint() {""",
    """/** 导出列表：把当前筛选后的行导成 CSV（Excel 可直接打开）。 */
function exportList() {
  const list = filteredRows.value && filteredRows.value.length ? filteredRows.value : rows
  if (!list.length) { ElMessage.warning('没有可导出的数据'); return }
  const head = ['体检号', '姓名', '性别', '年龄', '单位合同', '套餐', '总价', '备注', '门诊号', '结算状态', '付费状态']
  const lines = [head.join(',')]
  list.forEach((r) => {
    const cells = [r.no, r.name, r.sex, r.age, r.contract, r.pkgName, num2(r.total), r.remark, r.clinicNo, r.settled, r.paid]
    lines.push(cells.map((v) => `"${String(v == null ? '' : v).replace(/"/g, '""')}"`).join(','))
  })
  const blob = new Blob(['\\ufeff' + lines.join('\\r\\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = `在检人员-${new Date().toISOString().slice(0, 10)}.csv`
  a.click()
  URL.revokeObjectURL(a.href)
  toast(`已导出 ${list.length} 条`, 'ok')
}
function doPrint() {""", 'exportList')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
