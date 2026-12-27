# -*- coding: utf-8 -*-
import io

def load(p): return io.open(p, encoding='utf-8').read()
def save(p, s): io.open(p, 'w', encoding='utf-8', newline='\n').write(s)

# A) 体检类型：模板不再伪造兜底
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\system\ExamType.vue'
s = load(p)
old = """  templates.value = await v2Try(v2Api.reportTemplates(row.itemCode), [
    { templateId: 'TPL-' + row.itemCode, templateName: row.itemName + '报告', templateVersion: 'v1.0' }
  ])"""
new = """  templates.value = await v2Try(v2Api.reportTemplates(row.itemCode), [])"""
if old in s:
    s = s.replace(old, new, 1); print('OK   A ExamType templates')
else:
    print('MISS A')
save(p, s)

# B) v2Try：删除「空数组回落非空 fallback」分支，接口空就是空
p2 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\utils\v2.js'
s2 = load(p2)
i = s2.find('export async function v2Try')
print(s2[i:i+520])
