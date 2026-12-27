# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-parent\hms-admin-api\src\main\java\com\hms\admin\v2\V2DataStore.java'
s = io.open(p, encoding='utf-8').read()
start = s.find("    /** V3：体检科室（图一「编辑科室」字段：含三项病史与全科体检标记）。 */")
end = s.find("    private void initContracts() {")
if start < 0 or end <= start:
    print('MISS block'); raise SystemExit(1)
s = s[:start] + s[end:]
print('OK   removed initExamDepartments + examDept factory')
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)

# 检查是否还有对已删方法的引用
import re
for name in ['initExamDepartments', 'examDept(']:
    idx = [m.start() for m in re.finditer(re.escape(name), s)]
    print(name, '剩余引用', len(idx))
