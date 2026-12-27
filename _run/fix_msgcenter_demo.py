# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\components\MessageCenter.vue'
s = io.open(p, encoding='utf-8').read()
start = s.find("// 登录时加载当日 AB 阳性、随访任务、积案提醒，常驻红点由 store 汇总\nconst demo = {")
end = s.find("async function load()")
if start < 0 or end <= start:
    print('MISS block'); raise SystemExit(1)
s = s[:start] + "// 登录时加载当日 AB 阳性、随访任务、积案提醒，常驻红点由 store 汇总\n" + s[end:]
print('OK   removed demo msgs')

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

rep("""  if (!rows.length) rows = demo[tab.value] || []
  list.value = rows.map((m) => ({ ...m, read: readIds.value.includes(m.id) }))
  store.setUnread(Object.values(demo).flat().filter((m) => !readIds.value.includes(m.id)).length)""",
    """  list.value = rows.map((m) => ({ ...m, read: readIds.value.includes(m.id) }))
  store.setUnread(list.value.filter((m) => !m.read).length)""", 'load')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
