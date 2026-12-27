# -*- coding: utf-8 -*-
import io

def load(p): return io.open(p, encoding='utf-8').read()
def save(p, s): io.open(p, 'w', encoding='utf-8', newline='\n').write(s)

# ---------- A) 体检科室：删演示科室 ----------
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\kb\ExamDepartment.vue'
s = load(p)
start = s.find("const demoDepts = [")
end = s.find("async function fetchRows")
if start >= 0 and end > start:
    s = s[:start] + s[end:]
    print('OK   A removed demoDepts')
else:
    print('MISS A block')
old = """  const list = await v2Try(v2Api.examDeptList(), demoDepts)
  let data = (Array.isArray(list) && list.length ? list : demoDepts).map((r) => ({ ...r }))"""
new = """  const list = await v2Try(v2Api.examDeptList(), [])
  let data = (Array.isArray(list) ? list : []).map((r) => ({ ...r }))"""
if old in s:
    s = s.replace(old, new, 1); print('OK   A fetchRows')
else:
    print('MISS A fetchRows')
save(p, s)

# ---------- B) 现场登记(旧版)：去掉假登记号/假导检单兜底 ----------
p2 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\OnsiteRegister.vue'
s2 = load(p2)
start2 = s2.find("  const fallbackNo = localVisitNo()")
end2 = s2.find("  logAction(PAGE, 'register.save', `现场登记保存：")
if start2 >= 0 and end2 > start2:
    new2 = """  const res = await v2Try(v2Api.visitSave(payload), null)
  const r = res && res.visitNo ? res : null
  if (!r) {
    ElMessage.error('登记保存失败：后端未返回体检号，请检查网络与后端服务后重试')
    return
  }
  guide.value = { ...r, name: form.name, items: Array.isArray(r.items) ? r.items : [] }
  savedVisitNo.value = r.visitNo
  await loadNextVisitNo()
"""
    s2 = s2[:start2] + new2 + s2[end2:]
    print('OK   B save-path')
else:
    print('MISS B block')
save(p2, s2)
