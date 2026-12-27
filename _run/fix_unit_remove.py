# -*- coding: utf-8 -*-
import io

def load(p): return io.open(p, encoding='utf-8').read()
def save(p, s): io.open(p, 'w', encoding='utf-8', newline='\n').write(s)

base = r'D:\DownLoad\hms-frontend\hms-admin-web\src'

def rep(path, old, new, tag):
    p = base + '\\' + path
    s = load(p)
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1)
    save(p, s)
    print('OK  ', tag)

# 1) 导入抽屉底部去掉「去导入页」按钮
rep(r'views\unit\UnitRegister1.vue',
    """        <button v-else-if="drawer === 'import'" class="btn" @click="goRoster(current)">去导入页</button>\n""",
    "",
    'remove-btn')

# 2) 说明文案去掉「去导入页」指引
rep(r'views\unit\UnitRegister1.vue',
    """          <div class="note mt9"><b>正式入口</b><span>系统已有「单位人员导入」页面，支持真实 Excel 解析与落库，可点底部「去导入页」。</span></div>\n""",
    "",
    'remove-note')

# 3) 菜单去掉旧的「单位登记」
rep(r'layout\MainLayout.vue',
    """    { path: '/unit-register', title: '单位登记', icon: User },\n""",
    "",
    'menu-item')

# 4) 路由去掉旧的「单位登记」
rep(r'router\index.js',
    """  { path: 'unit-register', name: 'UnitRegister', component: () => import('@/views/unit/UnitWorkbench.vue'), meta: { title: '单位登记', perms: ['exam:register:list', 'kb:conclusion'] } },\n""",
    "",
    'route')

# 5) 子页面「返回单位登记」指向现存页面
for f in (r'views\unit\UnitRosterImport.vue', r'views\unit\UnitPackageSetup.vue'):
    p = base + '\\' + f
    s = load(p)
    n = s.count("'/unit-register'")
    if n:
        s = s.replace("'/unit-register'", "'/unit-register-1'")
        save(p, s)
        print('OK   back-link', f.split('\\')[-1], n)
    else:
        print('MISS back-link', f.split('\\')[-1])
