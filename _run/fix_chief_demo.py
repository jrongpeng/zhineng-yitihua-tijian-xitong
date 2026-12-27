# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\chief\ChiefWorkbench.vue'
s = io.open(p, encoding='utf-8').read()
old_start = s.find("/** 阳性发现本地兜底")
old_end = s.find("const enabledCount = computed")
if old_start < 0 or old_end <= old_start:
    print('MISS block'); raise SystemExit(1)
s = s[:old_start] + s[old_end:]
print('OK   removed demoPositives')
s = s.replace("positives.value = (ps && ps.length) ? norm(ps) : demoPositives(props.visitNo)",
              "positives.value = norm(ps || [])", 1)
print('OK   load positives from api')
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
