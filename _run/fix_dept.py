# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\DeptExam.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

# 1 orgName 走系统参数
rep("""const orgName = '浙江省立同德医院翠苑院区'""",
    """const orgName = ref('')""", 'orgName-ref')
rep("""import { v2Api, v2Try, logAction, currentUser } from '@/utils/v2'""",
    """import { v2Api, v2Try, logAction, currentUser, loadParams } from '@/utils/v2'""", 'import-loadParams')
rep("""onMounted(async () => {
  document.addEventListener('click', onGlobalClick)""",
    """onMounted(async () => {
  loadParams().then((pm) => { orgName.value = pm['print.center.name'] || '' }).catch(() => {})
  document.addEventListener('click', onGlobalClick)""", 'onMounted-orgName')

# 2 删演示数据块：TEMPLATES / PERSONS / OTHER / mkItem / makeSampleCombos
start = s.find("/* ============ 演示数据（真实接口无数据时兜底，保证评审闭环） ============ */")
end = s.find("/* ============ 状态 ============ */")
if start != -1 and end != -1 and end > start:
    s = s[:start] + s[end:]
    print('OK   del-demo-block')
else:
    print('MISS del-demo-block')

# 3 状态初值
rep("""const visitInput = ref('900044959')
const person = ref({ ...PERSONS[0] })
const combos = ref(makeSampleCombos(PERSONS[0]))""",
    """const visitInput = ref('')
const person = ref({})
const combos = ref([])""", 'state-init')

rep("""const scanCandidates = ref([...PERSONS])""", """const scanCandidates = ref([])""", 'scanCandidates')
rep("""const unexaminedList = ref([...PERSONS])""", """const unexaminedList = ref([])""", 'unexaminedList')

# 4 其他科室项目不再回落演示清单
rep("""/** 其他科室项目（只读）：本科室以外的组合；无真实数据时回落演示清单 */
const otherRows = computed(() => {
  const others = combos.value.filter(c => (c.dept || '一般检查') !== workDept.value)
  if (!others.length) return OTHER""",
    """/** 其他科室项目（只读）：本科室以外的组合，均来自本次接诊的真实项目。 */
const otherRows = computed(() => {
  const others = combos.value.filter(c => (c.dept || '一般检查') !== workDept.value)
  if (!others.length) return []""", 'otherRows')

# 5 结果模板只走接口
rep("""  item.templates = arr.length ? arr : (TEMPLATES[item.name] || [])""",
    """  item.templates = arr""", 'templates')

# 6 scanIn 去本地演示人员分支
rep("""async function scanIn(no) {
  const local = PERSONS.find(p => p.no === no)
  let r = null""",
    """async function scanIn(no) {
  let r = null""", 'scanIn-local')

rep("""    } else if (local) {
      applySamplePerson(local)
      toast(`已接诊 ${local.name}（${no}）· 演示数据`, 'ok')
    } else if (r?.person) {""",
    """    } else if (r?.person) {""", 'scanIn-branch1')

rep("""  } catch (e) {
    if (local) { applySamplePerson(local); toast(`已接诊 ${local.name}（${no}）· 演示数据`, 'ok') }
    else toast('刷号失败：' + (e?.message || '接口异常'), 'bad')
  }""",
    """  } catch (e) {
    toast('刷号失败：' + (e?.message || '接口异常'), 'bad')
  }""", 'scanIn-branch2')

# 7 删 applySamplePerson
start = s.find("function applySamplePerson(p) {")
if start != -1:
    end = s.find("async function loadAdvice(no, combo) {", start)
    if end > start:
        s = s[:start] + s[end:]
        print('OK   del-applySamplePerson')
    else:
        print('MISS del-applySamplePerson(end)')
else:
    print('MISS del-applySamplePerson')

# 8 协助诊断按钮
rep("""<button class="btn xs light" @click="toast('已打开协助诊断（演示）')">协助诊断</button>""",
    """<button class="btn xs light" @click="toast('协助诊断：接口待接入', 'bad')">协助诊断</button>""", 'assist-diag')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
