# -*- coding: utf-8 -*-
import io, re
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\Workbench.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

# 1) 计数归零 + 除零保护
rep("""const doneCount = ref(26)
const todoCount = ref(12)
const overdueCount = ref(3)
const donePct = computed(() => Math.round((doneCount.value / (doneCount.value + todoCount.value)) * 100))
const ringOffset = computed(() => 163.4 * (1 - donePct.value / 100))""",
"""const doneCount = ref(0)
const todoCount = ref(0)
const overdueCount = ref(0)
const donePct = computed(() => {
  const total = doneCount.value + todoCount.value
  return total > 0 ? Math.round((doneCount.value / total) * 100) : 0
})
const ringOffset = computed(() => 163.4 * (1 - donePct.value / 100))""", 'counts')

# 2) 常用功能右上角待办数：改为接口/真实待办接入前不显示
rep("""const pendingMap = { '/pre-chief': 6, '/dept-result': 4, '/report': 2, '/audit': 1, '/followup': 2 }""",
    """const pendingMap = {}""", 'pendingMap')

# 3) 默认常用功能点击次数归零
s2 = re.sub(r"clickCount: \d+", "clickCount: 0", s)
if s2 != s:
    print('OK   defaultFavs clickCount -> 0', s.count('clickCount:'))
    s = s2

# 4) 提醒列表清空
rep("""const reminders = ref([
  { id: 'r1', lv: 'r', title: 'A 级危急', text: '王五 · 肌钙蛋白异常', time: '今日 09:32', desc: '需 30 分钟内电话通知本人', action: '去处理', path: '/positive', done: false },
  { id: 'r2', lv: 'y', title: '报告超时', text: '2 份报告超 24 小时未总审', time: '昨日 17:40', desc: '积案将影响出报告时效考核', action: '去处理', path: '/audit', done: false },
  { id: 'r3', lv: 'y', title: '随访逾期', text: '王五 · 糖尿病随访工单', time: '今日 07:40', desc: '已逾期 1 天', action: '去处理', path: '/followup', done: false },
  { id: 'r4', lv: 'g', title: '系统通知', text: '今日 14:00 超声设备维护', time: '今日 08:00', desc: '影响 12 人预约，需改约', action: '查看', path: '', done: false }
])""",
    """const reminders = ref([])""", 'reminders')

# 5) 待办任务清空
rep("""const todoTasks = [
  { name: '预总检 · 王五', due: '10:30', st: '超时', tone: 'r', path: '/pre-chief' },
  { name: '总审 · 李静等 6 人', due: '11:00', st: '进行中', tone: 'y', path: '/audit' },
  { name: '阳性处理 · 刘建国', due: '11:30', st: '待处理', tone: 'y', path: '/positive' },
  { name: '报告打印 · 赵敏', due: '14:00', st: '待开始', tone: 'b', path: '/report' },
  { name: '随访派单 · 慢病 8 人', due: '16:00', st: '待开始', tone: 'b', path: '/followup' }
]""",
    """const todoTasks = []""", 'todoTasks')

# 6) 已完成任务清空
rep("""const doneTasks = [
  { name: '预总检 · 陈芳', time: '09:12', result: '已通过' },
  { name: '总审 · 张伟', time: '08:56', result: '已通过' },
  { name: '阳性处理 · 孙丽', time: '08:40', result: '已电话告知' },
  { name: '报告打印 · 团体 12 份', time: '08:21', result: '已交付' }
]""",
    """const doneTasks = []""", 'doneTasks')

# 7) onMounted 去掉按 12 反推
rep("""    const read = JSON.parse(localStorage.getItem(REM_KEY) || '[]')
    reminders.value.forEach((r) => { if (read.includes(r.id)) r.done = true })
    todoCount.value = Math.max(12 - read.length, 0)""",
    """    const read = JSON.parse(localStorage.getItem(REM_KEY) || '[]')
    reminders.value.forEach((r) => { if (read.includes(r.id)) r.done = true })""", 'onMounted')

# 8) 模板：提醒 / 已完成 空态
rep("""        <div v-for="r in reminders" :key="r.id" class="ri" :class="['lv-' + r.lv, { done: r.done }]">""",
    """        <div v-if="!reminders.length" class="empty">暂无提醒</div>
        <div v-for="r in reminders" :key="r.id" class="ri" :class="['lv-' + r.lv, { done: r.done }]">""", 'empty-reminders')

rep("""        <div v-for="t in doneTasks" :key="t.name" class="tr">""",
    """        <div v-if="!doneTasks.length" class="empty">暂无已完成任务</div>
        <div v-for="t in doneTasks" :key="t.name" class="tr">""", 'empty-done')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
