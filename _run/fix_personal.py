# -*- coding: utf-8 -*-
import io

def patch(path, pairs, label):
    s = io.open(path, encoding='utf-8').read()
    for old, new, tag in pairs:
        if old not in s:
            print('MISS', label, tag)
        else:
            s = s.replace(old, new, 1)
            print('OK  ', label, tag)
    io.open(path, 'w', encoding='utf-8', newline='\n').write(s)

# ---------- PersonalRegister：读卡面板去示例证件数据 ----------
p1 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\PersonalRegister.vue'
s = io.open(p1, encoding='utf-8').read()
start = s.find('/* ============ 读卡面板 ============ */')
end = s.find('/* 渠道 → 对应证件类型（多渠道勾选时合并到证件类型 CHECKBOX） */')
if start != -1 and end > start:
    s = s[:start] + '/* ============ 读卡面板 ============ */\n' + s[end:]
    print('OK   del READ_DEMO')
else:
    print('MISS del READ_DEMO')

old_read = """function doRead() {
  if (!deviceConnected.value) return ElMessage.warning('设备已断开，请先连接读卡设备')
  const codes = checkedChannels.value.filter(c => channels.value.some(x => x.code === c && x.enabled))
  if (!codes.length) return ElMessage.warning('请至少勾选一种证件读取方式')
  // 多渠道读取：以首个含证件信息的渠道为主，合并各渠道带出的证件类型
  const reads = codes.map(c => ({ code: c, data: READ_DEMO[c] })).filter(x => x.data)
  const primary = reads.find(x => x.data.idCard)?.data || reads[0]?.data || READ_DEMO.IDCARD
  Object.assign(form, primary)"""
new_read = """async function doRead() {
  if (!deviceConnected.value) return ElMessage.warning('设备已断开，请先连接读卡设备')
  const codes = checkedChannels.value.filter(c => channels.value.some(x => x.code === c && x.enabled))
  if (!codes.length) return ElMessage.warning('请至少勾选一种证件读取方式')
  const no = String(form.idCard || '').trim().toUpperCase()
  if (!no) return ElMessage.warning('读卡设备未接入：请手工录入证件号码，或接好设备后重试')
  // 以证件号码解析出的真实信息为准，合并各渠道对应的证件类型
  let primary = { name: form.name, idCard: no, gender: form.gender, birthday: form.birthday }
  try {
    const r = await regApi.parseIdCard(no)
    if (r) {
      primary = {
        ...primary,
        name: r.name || form.name, gender: r.sexFlag === '2' ? '女' : (r.sexFlag === '1' ? '男' : form.gender),
        birthday: r.birthday || form.birthday
      }
    }
  } catch (e) { /* 解析服务未就绪时保留已录入信息 */ }
  Object.assign(form, primary)"""
if old_read in s:
    s = s.replace(old_read, new_read, 1); print('OK   doRead')
else:
    print('MISS doRead')

s = s.replace("import { v2Api, v2Try, logAction, currentUser } from '@/utils/v2'",
              "import { v2Api, v2Try, logAction, currentUser } from '@/utils/v2'\nimport { regApi } from '@/utils/reg'", 1)
print('OK   import regApi' if 'regApi' in s else 'MISS import regApi')
io.open(p1, 'w', encoding='utf-8', newline='\n').write(s)

# ---------- FaceVerifyDialog：模拟抓拍默认关闭 ----------
p2 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\components\FaceVerifyDialog.vue'
patch(p2, [
    ("useMockMode: { type: Boolean, default: true }",
     "useMockMode: { type: Boolean, default: false }", 'useMockMode-default'),
], 'FaceVerify')
