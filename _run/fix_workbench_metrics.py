# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\Workbench.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

rep("""              <div class="t">{{ doneCount }} / {{ doneCount + todoCount }} 项 <em>+9%</em></div>""",
    """              <div class="t">{{ doneCount }} / {{ doneCount + todoCount }} 项</div>""", 'rate-t')

rep("""              <div class="k">平均总检时长</div>
              <div class="v">4<small>分12秒</small></div>
              <div class="t">院内均值 5 分 30 秒</div>""",
    """              <div class="k">平均总检时长</div>
              <div class="v">—</div>
              <div class="t">统计接口待接入</div>""", 'duration')

rep("""              <div class="k">报告退回率</div>
              <div class="v">1.8<small>%</small></div>
              <div class="t">本月 3 / 168 份</div>""",
    """              <div class="k">报告退回率</div>
              <div class="v">—</div>
              <div class="t">统计接口待接入</div>""", 'reject')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
