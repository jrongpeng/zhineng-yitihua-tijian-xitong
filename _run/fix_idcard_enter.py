# -*- coding: utf-8 -*-
import io, sys

def patch(path, pairs):
    with io.open(path, encoding='utf-8', newline='') as f:
        s = f.read()
    for old, new in pairs:
        c = s.count(old)
        if c != 1:
            print('MISS/AMBIG x%d: %r' % (c, old[:90]))
            sys.exit(1)
        s = s.replace(old, new)
        print('OK:', old.splitlines()[0].strip()[:70])
    with io.open(path, 'w', encoding='utf-8', newline='') as f:
        f.write(s)
    print('WROTE', path)

P = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\OnsiteRegisterV2.vue'
patch(P, [
 # 1) 引入身份证本地解析
 ("""import { regApi, money } from '@/utils/reg'""",
  """import { regApi, money } from '@/utils/reg'
import { parseIdCard as parseIdCardLocal } from '@/utils/idcard'"""),
 # 2) 输入框回车触发校验
 ("""                    <input ref="idCardInput" v-model.trim="form.idCardNo" class="inp" data-f="idCardNo" placeholder="读卡自动填入，或手工录入 18 位号码"
                      :class="{ bad: errors.idCardNo }" @blur="onIdCardBlur" />""",
  """                    <input ref="idCardInput" v-model.trim="form.idCardNo" class="inp" data-f="idCardNo"
                      placeholder="读卡自动填入，或手工录入 18 位号码后按回车校验"
                      :class="{ bad: errors.idCardNo }" @blur="onIdCardBlur" @keyup.enter="onIdCardEnter" />"""),
 # 3) 本地解析回填 + 回车校验函数
 ("""async function onIdCardBlur() {
  const no = form.idCardNo
  if (!/^\\d{17}[\\dXx]$/.test(no)) return
  if (no !== archNoDone.value) clearArchiveFilled()
  try {
    const r = await regApi.parseIdCard(no)
    if (r) {
      if (!form.name && r.name) form.name = r.name
      if (r.birthday) form.birthday = r.birthday
      if (r.sexFlag) form.sexFlag = r.sexFlag
      if (r.age) form.age = r.age
      else syncAge()
    }
  } catch (e) { /* 解析失败不阻塞 */ }
  loadArchiveFlag(no)
}""",
  """/** 本地按身份证号校验并回填出生日期 / 性别（字典码 1男 2女）/ 年龄；返回解析结果，valid=false 即校验不通过 */
function fillIdCardFields(raw) {
  const p = parseIdCardLocal(raw)
  if (!p.valid) return p
  form.idCardNo = p.id
  if (p.birthday) form.birthday = p.birthday
  if (p.sex) form.sexFlag = p.sex === '男' ? '1' : '2'
  if (p.age !== '' && p.age != null) form.age = Number(p.age)
  return p
}

/** 证件号码按回车：校验 18 位身份证（位数 / 出生日期 / 校验位），通过后自动算出出生日期、性别、年龄 */
async function onIdCardEnter() {
  const raw = String(form.idCardNo || '').trim().toUpperCase()
  if (!raw) { errors.idCardNo = '请填写证件号码'; idCardInput.value?.focus(); return }
  if (String(form.idTypeFlag || '01') !== '01') { onIdCardBlur(); return } // 非居民身份证不做身份证校验，只回填档案
  const p = fillIdCardFields(raw)
  if (!p.valid) {
    errors.idCardNo = `身份证号校验不通过：${p.err}`
    ElMessage.error(`身份证号校验不通过：${p.err}，请核对后重试`)
    idCardInput.value?.focus()
    return
  }
  errors.idCardNo = ''
  if (p.id !== archNoDone.value) clearArchiveFilled()
  ElMessage.success(`身份证号校验通过：${p.sex} · 出生 ${p.birthday} · ${p.age} 岁`)
  try {
    const r = await regApi.parseIdCard(p.id)
    if (r && !form.name && r.name) form.name = r.name
  } catch (e) { /* 后端拿不到姓名不影响本地解析结果 */ }
  loadArchiveFlag(p.id)
}

async function onIdCardBlur() {
  const no = String(form.idCardNo || '').trim().toUpperCase()
  if (!/^\\d{17}[\\dX]$/.test(no)) return
  if (no !== archNoDone.value) clearArchiveFilled()
  const p = fillIdCardFields(no)
  if (p.valid) {
    try {
      const r = await regApi.parseIdCard(p.id)
      if (r && !form.name && r.name) form.name = r.name
    } catch (e) { /* 解析失败不阻塞 */ }
  }
  loadArchiveFlag(no)
}"""),
])
