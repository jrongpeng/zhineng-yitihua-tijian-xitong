# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\InspectListV2.vue'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

rep("""const arcDA = computed(() => 'DA' + String(11058056))
const arcId = computed(() => '330281199412222539')
const arcPhone = computed(() => '13488888888')""",
    """const arcDA = computed(() => arcRow.value.archiveNo || '')
const arcId = computed(() => arcRow.value.idCard || '')
const arcPhone = computed(() => arcRow.value.phone || '')""", 'arcId/phone')

rep("""const arcBase = computed(() => [
  ['姓名', arcRow.value.name], ['性别', arcRow.value.sex], ['年龄', arcRow.value.age + ' 岁'], ['出生日期', '1994-12-22'],
  ['证件类型', '居民身份证'], ['证件号码', arcId.value], ['手机号', arcPhone.value], ['国籍', '中国'],
  ['民族', '汉族'], ['婚姻状况', '其他'], ['文化程度', ''], ['职业', ''],
  ['户籍类别', ''], ['户籍地址', ''], ['工作单位', arcUnitName.value], ['用户等级', ''],
  ['家庭住址', ''], ['介绍人', ''], ['备注', ''], ['体检类别', '健康体检']
])
const arcVital = computed(() => [
  ['身高', ''], ['体重', '62 kg'], ['心率', '78 次/分'], ['收缩压', '118 mmHg'], ['舒张压', '76 mmHg']
])
const arcExam = computed(() => [
  ['体检号', arcRow.value.no], ['体检日期', '2026-12-10'], ['登记类型', '个人'], ['体检方式', '体检'],
  ['单位套餐名称', arcRow.value.pkgName], ['合同名称', arcRow.value.contract], ['是否定额', '否'], ['定额金额', ''],
  ['被代检体检号', ''], ['代检金额', ''], ['复检号', ''], ['档案号', arcDA.value]
])
const arcStatus = computed(() => [
  ['体检状态', '登记'], ['总检状态', '待总检'], ['上传状态', '未上传'], ['报告状态', '未生成'],
  ['证件状态', '已核验'], ['被代检', '否'], ['延检状态', '否'], ['挂账状态', '否'],
  ['冻结状态', '未冻结'], ['个人结算状态', '已结算'], ['单位结算状态', '无需结算'], ['接种状态', '未接种'],
  ['转卡状态', '未保存'], ['分配状态', '已分配'], ['有无体检结果', '无'], ['排队号', 'A023'],
  ['HIS建档就诊卡号', ''], ['互认标记', '否']
])
const arcUnit = computed(() => [
  ['单位名称', arcUnitName.value], ['单位合同名称', arcRow.value.contract],
  ['社会信用代码', '91330100MA2AB3XY7K'], ['部门', '生产部'], ['工号', 'HJ-0421']
])
const arcOcc = computed(() => [
  ['工种', ''], ['总工龄', '0 年'], ['接害工龄', '0 年 0 月'], ['开始接害日期', '']
])
const arcStu = computed(() => [
  ['学年', ''], ['学校名称', ''], ['年级', ''], ['班级', ''], ['生源', ''], ['学籍证号', ''], ['专业', ''], ['是否住校', '']
])
const arcAbroad = computed(() => [
  ['出入境类型', '出境'], ['起始国家', ''], ['前往国家', ''], ['人员类别', '']
])
const arcOps = computed(() => [
  ['登记人员', '戴***康'], ['登记日期', '2026-12-10 11:03:06'], ['预检日期', '2026-12-10'], ['体检日期', '2026-12-10'],
  ['预备总检人员', ''], ['预备总检日期', ''], ['撤销预备总检人员', ''], ['撤销预备总检日期', ''],
  ['强制科室结束人员', ''], ['强制科室结束日期', '']
])""",
    """const rv = () => arcRow.value || {}
const arcBase = computed(() => [
  ['姓名', rv().name || ''], ['性别', rv().sex || ''], ['年龄', rv().age ? rv().age + ' 岁' : ''], ['出生日期', rv().birth || ''],
  ['证件类型', rv().idType || ''], ['证件号码', arcId.value], ['手机号', arcPhone.value], ['国籍', rv().nation || ''],
  ['民族', rv().ethnic || ''], ['婚姻状况', rv().marriage || ''], ['文化程度', rv().edu || ''], ['职业', rv().job || ''],
  ['户籍类别', rv().houseType || ''], ['户籍地址', rv().houseAddr || ''], ['工作单位', arcUnitName.value], ['用户等级', rv().userLevel || ''],
  ['家庭住址', rv().homeAddr || ''], ['介绍人', rv().introducer || ''], ['备注', rv().remark || ''], ['体检类别', rv().examType || '']
])
const arcVital = computed(() => [
  ['身高', rv().height ? rv().height + ' cm' : ''], ['体重', rv().weight ? rv().weight + ' kg' : ''],
  ['心率', rv().heartRate ? rv().heartRate + ' 次/分' : ''],
  ['收缩压', rv().sbp ? rv().sbp + ' mmHg' : ''], ['舒张压', rv().dbp ? rv().dbp + ' mmHg' : '']
])
const arcExam = computed(() => [
  ['体检号', rv().no || ''], ['体检日期', rv().examDate || ''], ['登记类型', rv().regType || ''], ['体检方式', rv().examWay || ''],
  ['单位套餐名称', rv().pkgName || ''], ['合同名称', rv().contract || ''], ['是否定额', rv().quota ? '是' : ''], ['定额金额', rv().quotaAmt || ''],
  ['被代检体检号', rv().proxyNo || ''], ['代检金额', rv().proxyAmt || ''], ['复检号', rv().reexamNo || ''], ['档案号', arcDA.value]
])
const arcStatus = computed(() => [
  ['体检状态', rv().examStatus || ''], ['总检状态', rv().chiefStatus || ''], ['上传状态', rv().uploadStatus || ''], ['报告状态', rv().reportStatus || ''],
  ['证件状态', rv().idStatus || ''], ['被代检', rv().proxyNo ? '是' : ''], ['延检状态', rv().delayStatus || ''], ['挂账状态', rv().creditStatus || ''],
  ['冻结状态', rv().frozenStatus || ''], ['个人结算状态', rv().settled || ''], ['单位结算状态', rv().unitSettle || ''], ['接种状态', rv().vaccineStatus || ''],
  ['转卡状态', rv().cardStatus || ''], ['分配状态', rv().assignStatus || ''], ['有无体检结果', rv().hasResult ? '有' : ''], ['排队号', rv().queueNo || ''],
  ['HIS建档就诊卡号', rv().hisCardNo || ''], ['互认标记', rv().mutualFlag || '']
])
const arcUnit = computed(() => [
  ['单位名称', arcUnitName.value], ['单位合同名称', rv().contract || ''],
  ['社会信用代码', rv().creditCode || ''], ['部门', rv().deptName || ''], ['工号', rv().staffNo || '']
])
const arcOcc = computed(() => [
  ['工种', rv().jobType || ''], ['总工龄', rv().workYears ? rv().workYears + ' 年' : ''],
  ['接害工龄', rv().exposeYears || ''], ['开始接害日期', rv().exposeDate || '']
])
const arcStu = computed(() => [
  ['学年', rv().schoolYear || ''], ['学校名称', rv().schoolName || ''], ['年级', rv().grade || ''], ['班级', rv().className || ''], ['生源', rv().studentSource || ''], ['学籍证号', rv().studentNo || ''], ['专业', rv().major || ''], ['是否住校', rv().boarding || '']
])
const arcAbroad = computed(() => [
  ['出入境类型', rv().abroadType || ''], ['起始国家', rv().abroadFrom || ''], ['前往国家', rv().abroadTo || ''], ['人员类别', rv().abroadCategory || '']
])
const arcOps = computed(() => [
  ['登记人员', rv().regBy || ''], ['登记日期', rv().regDate || ''], ['预检日期', rv().preDate || ''], ['体检日期', rv().examDate || ''],
  ['预备总检人员', rv().preChiefBy || ''], ['预备总检日期', rv().preChiefDate || ''], ['撤销预备总检人员', ''], ['撤销预备总检日期', ''],
  ['强制科室结束人员', ''], ['强制科室结束日期', '']
])""", 'arc-computeds')

rep("""<button class="rb" @click="toast('入队：已加入叫号队列，序号 A023', 'ok')">""",
    """<button class="rb" @click="toast('入队：接口待接入', 'err')">""", 'queue-btn')

rep("""<div class="who">登记人员 <b>戴***康</b> · 登记日期 <b>2026-12-10 11:03:06</b> · 最近更新 <b>2026-12-18 09:41</b></div>""",
    """<div class="who">登记人员 <b>{{ arcRow.regBy || '—' }}</b> · 登记日期 <b>{{ arcRow.regDate || '—' }}</b> · 最近更新 <b>{{ arcRow.updateDate || '—' }}</b></div>""", 'who-bar')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
