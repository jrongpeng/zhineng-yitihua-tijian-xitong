# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\InspectList.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

rep("""<button class="rb" @click="toast('入队：已加入叫号队列，序号 A023', 'ok')">""",
    """<button class="rb" @click="toast('入队：接口待接入', 'err')">""", 'queue-btn')
rep("""<div class="who">登记人员 <b>戴***康</b> · 登记日期 <b>2026-12-10 11:03:06</b> · 最近更新 <b>2026-12-18 09:41</b></div>""",
    """<div class="who">登记人员 <b>{{ arcRow.regBy || '—' }}</b> · 登记日期 <b>{{ arcRow.regDate || '—' }}</b> · 最近更新 <b>{{ arcRow.updateDate || '—' }}</b></div>""", 'who-bar')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
