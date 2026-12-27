# -*- coding: utf-8 -*-
import io, re

files = [
    r'D:\DownLoad\hms-frontend\hms-admin-web\src\components\KbMaintain.vue',
    r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\enterprise\GroupContract.vue',
    r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\system\OperLog.vue',
]
old = "    if (v === '' || v == null || Array.isArray(v)) return true"
new = "    if (v === '' || v == null || typeof v === 'object') return true"
for p in files:
    s = io.open(p, encoding='utf-8').read()
    if old in s:
        s = s.replace(old, new)
        io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
        print('OK  ', p.split('\\')[-1])
    else:
        print('MISS', p.split('\\')[-1])
