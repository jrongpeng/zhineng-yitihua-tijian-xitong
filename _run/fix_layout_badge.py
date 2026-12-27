# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\layout\MainLayout.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

rep("""        <div class="alert" @click="router.push('/workbench')">""",
    """        <div v-if="todoCount > 0" class="alert" @click="router.push('/workbench')">""", 'alert-vif')

rep("""const badges = reactive({ '/workbench': 12, '/onsite-register': 8, '总检管理': 3, '/positive': 2, '/followup': 4 })""",
    """const badges = reactive({})""", 'badges-empty')

rep("""const overdueCount = ref(3)""",
    """const overdueCount = ref(0)""", 'overdue-zero')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
