# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\OnsiteRegisterV2.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

# 1 删除“演示”快捷按钮
rep("""              <button class="btn sm" @click="voiceTextOpen = !voiceTextOpen">粘贴</button>
              <button class="btn sm" @click="fillDemoVoice">演示</button>""",
    """              <button class="btn sm" @click="voiceTextOpen = !voiceTextOpen">粘贴</button>""", 'del-demo-btn')

# 2 删除 fillDemoVoice
rep("""function fillDemoVoice() {
  voiceTextOpen.value = true
  voiceText.value = '车间噪音大，最近耳朵嗡嗡响，想查听力和血脂；另外血压有点高，今年 45 岁，男。'
  ElMessage.success('已填入示例对话，可点「生成推荐」')
}
""", "", 'del-fillDemoVoice')

# 3 提示文案
rep("""当前倾听为本地占位，推荐走真实接口。""",
    """倾听需接入语音识别服务，推荐走真实接口。""", 'voice-hint')

# 4 readCard 去硬编码证件号与示例姓名
rep("""async function readCard() {
  if (cardReading.value) return
  cardReading.value = true
  const no = '110101199003072316'
  try {
    form.idCardNo = no
    form.idTypeFlag = '01'
    try {
      const r = await regApi.parseIdCard(no)
      if (r) {
        form.name = r.name || '张三'
        if (r.birthday) form.birthday = r.birthday
        if (r.sexFlag) form.sexFlag = r.sexFlag
        if (r.age) form.age = r.age
      } else { form.name = '张三' }
    } catch (e) { form.name = form.name || '张三' }
    cardConnected.value = true
    // 读卡照：真实落库，登记前就能按证件号取回
    try {
      const p = await regApi.cardDemoPhoto(form.name || '张三')
      if (p?.photo) {
        form.idcardPhoto = p.photo
        idcardPhotoTime.value = nowTime()
        await regApi.savePhoto({ idCardNo: no, idcardPhoto: p.photo })
      }
    } catch (e) { /* 读卡照服务未就绪不阻塞登记 */ }
    loadArchiveFlag(no)
    ElMessage.success('读卡成功，已回填身份信息并显示证件照（设备已占用）')
  } finally { cardReading.value = false }
}""",
    """async function readCard() {
  if (cardReading.value) return
  const no = String(form.idCardNo || '').trim().toUpperCase()
  if (!/^\\d{17}[\\dX]$/.test(no)) {
    ElMessage.warning('未检测到读卡设备：请手工录入 18 位身份证号，系统会自动解析出生日期与性别')
    return
  }
  cardReading.value = true
  try {
    form.idTypeFlag = form.idTypeFlag || '01'
    try {
      const r = await regApi.parseIdCard(no)
      if (r) {
        if (r.name) form.name = r.name
        if (r.birthday) form.birthday = r.birthday
        if (r.sexFlag) form.sexFlag = r.sexFlag
        if (r.age) form.age = r.age
      }
    } catch (e) { /* 解析服务未就绪时按本地证件号规则继续 */ }
    cardConnected.value = true
    // 读卡照：已存过则取回，未存过留待现场拍照
    try {
      const p = await regApi.getPhoto({ idCardNo: no })
      if (p?.idcardPhoto) { form.idcardPhoto = p.idcardPhoto; idcardPhotoTime.value = nowTime() }
    } catch (e) { /* 读卡照服务未就绪不阻塞登记 */ }
    loadArchiveFlag(no)
    ElMessage.success('已回填身份信息')
  } finally { cardReading.value = false }
}""", 'readCard')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
