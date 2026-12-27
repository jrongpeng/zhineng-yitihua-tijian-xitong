# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\unit\UnitRegister1.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

# 1) 新增「本次导入结果」状态（初始为空，不再写死演示结果）
rep("""const footSum = computed(() => {""",
    """const importLast = ref(null)   // 本次会话最近一次导入结果（初始为空，不预置演示数据）

const footSum = computed(() => {""", 'state')

# 2) 底部汇总不再写死「上次导入 2025-12-15 · 新增 46 人 / 跳过 2 人」
rep("""  if (drawer.value === 'import') return '上次导入 2025-12-15 · 新增 46 人 / 跳过 2 人'""",
    """  if (drawer.value === 'import') {
    const l = importLast.value
    if (!l) return '选择文件后点「开始导入」，身份证号重复的行按更新处理'
    return `上次导入 ${l.date} · 新增 <b>${l.ok}</b> 人${l.fail ? ` / 跳过 <b>${l.fail}</b> 人` : ''}`
  }""", 'footSum')

# 3) 导入成功后记录真实结果
rep("""    const ok = Number(res?.success ?? res?.successCount ?? 0)
    const failRows = res?.failRows || []
    const fail = Number(res?.fail ?? res?.failCount ?? failRows.length)""",
    """    const ok = Number(res?.success ?? res?.successCount ?? 0)
    const failRows = res?.failRows || []
    const fail = Number(res?.fail ?? res?.failCount ?? failRows.length)
    importLast.value = { date: new Date().toLocaleDateString('zh-CN'), ok, fail }""", 'record')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
