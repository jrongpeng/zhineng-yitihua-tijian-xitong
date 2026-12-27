# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\system\OperLog.vue'
s = io.open(p, encoding='utf-8').read()
start = s.find("const demoLogs = [")
end = s.find("async function fetchRows")
if start < 0 or end <= start:
    print('MISS block'); raise SystemExit(1)
s = s[:start] + s[end:]
print('OK   removed demoLogs')

old = """  const remote = await v2Try(v2Api.operLogList(params), demoLogs)
  let rows = Array.isArray(remote) && remote.length ? remote : demoLogs"""
new = """  const remote = await v2Try(v2Api.operLogList(params), [])
  let rows = Array.isArray(remote) ? remote : []"""
if old in s:
    s = s.replace(old, new, 1); print('OK   fetchRows')
else:
    print('MISS fetchRows')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
