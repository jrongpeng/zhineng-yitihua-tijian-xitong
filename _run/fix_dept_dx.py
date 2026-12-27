# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\DeptExam.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

rep("""const dxList = ref([{ code: '4153', name: '体重不足' }, { code: 'ZD5520173', name: '甲状腺弥漫性回声改变' }])
const adviceText = ref('体重指数<18.5 者为体重不足。请您注意合理加强营养，增加户外运动。甲状腺超声异常建议结合甲功五项，6 个月后复查。')""",
    """const dxList = ref([])
const adviceText = ref('')""", 'dx-init')

rep("""  adviceText.value = '体重指数<18.5 者为体重不足。请您注意合理加强营养，增加户外运动。甲状腺超声异常建议结合甲功五项，6 个月后复查。'""",
    """  adviceText.value = ''""", 'advice-reset')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
