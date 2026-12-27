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

# ---------------- ComboPickerPanel ----------------
P = r'D:\DownLoad\hms-frontend\hms-admin-web\src\components\reg\ComboPickerPanel.vue'
patch(P, [
 ("""import { ElMessage } from 'element-plus'""",
  """import { ElMessage, ElMessageBox } from 'element-plus'
import { medApi } from '@/utils/medicare'"""),
 ("""  /** 打开时预置勾选（视图替换切换页签后回显） */
  initialBasket: { type: Array, default: () => [] }
})""",
  """  /** 打开时预置勾选（视图替换切换页签后回显） */
  initialBasket: { type: Array, default: () => [] },
  /** 勾选组合时校验明细重复：与已选组合的体检项目有相同项则弹提醒并阻止加入 */
  dupCheck: { type: Boolean, default: false },
  /** 额外参与重复校验的组合（[{comboCode, comboName}]，如套餐里已添加的组合） */
  dupExtra: { type: Array, default: () => [] }
})"""),
 ("""const basketSum = computed(() => basket.value.reduce((a, b) => a + Number(b.price || 0), 0))""",
  """const basketSum = computed(() => basket.value.reduce((a, b) => a + Number(b.price || 0), 0))

/* ===== 组合明细缓存 + 重复明细校验（组合项目里含相同的体检项目时提醒并阻止加入） ===== */
const detailMap = ref(new Map())
let detailTask = null
async function ensureDetails() {
  if (detailMap.value.size) return detailMap.value
  if (!detailTask) {
    detailTask = medApi.comboWithItems().then((list) => {
      const m = new Map()
      for (const c of (list || [])) {
        m.set(String(c.comboCode || ''), (c.items || []).map((i) => ({ code: String(i.code || ''), name: i.name || String(i.code || '') })).filter((i) => i.code))
      }
      detailMap.value = m
      return m
    }).catch(() => new Map())
  }
  return detailTask
}
/** 待选组合与「已勾选 + dupExtra 里的组合」重复的明细：返回 [{combo, items}] */
async function dupHits(code) {
  const map = await ensureDetails()
  const mine = map.get(String(code)) || []
  if (!mine.length) return []
  const mineSet = new Set(mine.map((i) => i.code))
  const others = [
    ...basket.value.map((b) => ({ code: String(b.comboCode), name: b.comboName || String(b.comboCode) })),
    ...(props.dupExtra || []).map((b) => ({ code: String(b.comboCode), name: b.comboName || String(b.comboCode) }))
  ]
  const hits = []
  const done = new Set()
  for (const o of others) {
    if (o.code === String(code) || done.has(o.code)) continue
    done.add(o.code)
    const same = (map.get(o.code) || []).filter((i) => mineSet.has(i.code)).map((i) => i.name)
    if (same.length) hits.push({ combo: o.name, items: same })
  }
  return hits
}
function showDupTip(hits, name) {
  const lines = hits.map((h) => `· 与「${h.combo}」重复 ${h.items.length} 项：${h.items.slice(0, 8).join('、')}${h.items.length > 8 ? ` 等 ${h.items.length} 项` : ''}`)
  ElMessageBox.alert(
    `<div style="font-size:13px;line-height:1.85">「${name}」与已选组合含相同的体检项目，已阻止加入：`
    + `<div style="margin-top:6px;color:#b4453a">${lines.join('<br/>')}</div>`
    + `<div style="margin-top:8px;color:#7a8798">同一个项目不能重复记费；如确需加入，请先移除重复的组合项目。</div></div>`,
    '组合项目明细重复', { dangerouslyUseHTMLString: true, confirmButtonText: '知道了', type: 'warning' }
  ).catch(() => {})
}"""),
 ("""function toggleRow(c, forced) {
  if (sexBlocked(c)) { ElMessage.error(`「${c.comboName}」限${sexLabelOf(c.sexFlag)}，与受检人性别不符，不能添加`); return }
  if (alreadySet.value.has(c.comboCode)) { ElMessage.warning('该组合项目已添加，不可重复添加'); return }
  const k = basket.value.findIndex((x) => x.comboCode === c.comboCode)
  const want = forced === undefined ? k < 0 : !!forced
  if (want && k < 0) basket.value.push({ ...c })
  else if (!want && k >= 0) basket.value.splice(k, 1)
}""",
  """async function toggleRow(c, forced) {
  if (sexBlocked(c)) { ElMessage.error(`「${c.comboName}」限${sexLabelOf(c.sexFlag)}，与受检人性别不符，不能添加`); return }
  if (alreadySet.value.has(c.comboCode)) { ElMessage.warning('该组合项目已添加，不可重复添加'); return }
  const k = basket.value.findIndex((x) => x.comboCode === c.comboCode)
  const want = forced === undefined ? k < 0 : !!forced
  if (want && k < 0) {
    if (props.dupCheck) {
      const hits = await dupHits(c.comboCode)
      if (hits.length) { showDupTip(hits, c.comboName); return }
    }
    basket.value.push({ ...c })
  } else if (!want && k >= 0) basket.value.splice(k, 1)
}"""),
])

# ---------------- UnitRegister1 ----------------
P2 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\unit\UnitRegister1.vue'
patch(P2, [
 # 1) 工具函数
 ("""/** 组合项目带入后若项目库还没转出名称，用组合明细里的名字兜底 */""",
  """/** 组合的「单项相加」：组内各体检项目单价之和 */
function comboItemSum(c) {
  return Number((c?.items || []).reduce((a, i) => a + Number(i.price || 0), 0).toFixed(2))
}
/** 组合协议单价默认值：单项相加；单项价全为 0 时回退组合原价 */
function comboDefaultPrice(c) {
  const s = comboItemSum(c)
  return s > 0 ? s : Number(c?.price || 0)
}
/** 组合项目带入后若项目库还没转出名称，用组合明细里的名字兜底 */"""),
 # 2) 明细行
 ("""const pkgDetailRows = computed(() => (pkgForm.value?.items || []).map((code) => {
  const c = comboByCode.value.get(String(code))
  return {
    code: String(code),
    name: c?.comboName || String(code),
    dept: c?.deptName || '',
    price: Number(c?.price || 0),
    items: (c?.items || []).length
  }
}))""",
  """const pkgDetailRows = computed(() => (pkgForm.value?.items || []).map((code) => {
  const c = comboByCode.value.get(String(code))
  const sum = comboItemSum(c)
  return {
    code: String(code),
    name: c?.comboName || String(code),
    dept: c?.deptName || '',
    price: Number(c?.price || 0),
    std: Number(c?.price || 0),
    sumItem: sum,
    def: comboDefaultPrice(c),
    items: (c?.items || []).length
  }
}))"""),
 # 3) addComboToForm 默认协议价
 ("""  if (!items.includes(cb.comboCode)) items.push(cb.comboCode)
  if (prices[cb.comboCode] == null) prices[cb.comboCode] = Number(cb.price || 0)""",
  """  if (!items.includes(cb.comboCode)) items.push(cb.comboCode)
  if (prices[cb.comboCode] == null) prices[cb.comboCode] = comboDefaultPrice(comboByCode.value.get(String(cb.comboCode)) || cb)"""),
 # 4) togglePkgItem 默认协议价
 ("""    if (f.prices?.[code] == null) (f.prices || (f.prices = {}))[code] = Number(comboByCode.value.get(String(code))?.price || 0)""",
  """    if (f.prices?.[code] == null) (f.prices || (f.prices = {}))[code] = comboDefaultPrice(comboByCode.value.get(String(code)))"""),
 # 5) editPkg 回显默认价
 ("""    codes.forEach((c) => { prices[c] = Number(p.itemPrices?.[c] ?? comboByCode.value.get(c)?.price ?? 0) })""",
  """    codes.forEach((c) => {
      const saved = p.itemPrices?.[c]
      prices[c] = saved != null ? Number(saved) : comboDefaultPrice(comboByCode.value.get(String(c)))
    })"""),
 ("""    f.prices = Object.fromEntries(combos.map((c) => [c, Number(comboByCode.value.get(c)?.price || 0)]))""",
  """    f.prices = Object.fromEntries(combos.map((c) => [c, comboDefaultPrice(comboByCode.value.get(String(c)))]))"""),
 # 6) 原价合计 + 协议价自动
 ("""/** 已选组合的协议价合计（套餐原价），没填就取组合项目价 */
const pkgItemsSum = computed(() => {""",
  """/** 套餐原价 = 各组合原价（标准价）合计 */
const pkgOrigSum = computed(() => {
  const f = pkgForm.value
  if (!f) return '0.00'
  const sum = (f.items || []).reduce((a, c) => a + Number(comboByCode.value.get(String(c))?.price || 0), 0)
  return sum.toFixed(2)
})
/** 协议单价是否被手工改过：没改过就跟着「各组合协议单价相加」自动走 */
const pkgPriceManual = ref(false)
const pkgPriceAuto = computed(() => {
  const f = pkgForm.value
  if (!f) return 0
  return Number((f.items || []).reduce((a, c) => a + Number(f.prices?.[c] ?? comboDefaultPrice(comboByCode.value.get(String(c)))), 0).toFixed(2))
})
watch(pkgPriceAuto, (v) => {
  const f = pkgForm.value
  if (!f || pkgPriceManual.value) return
  f.price = Number(v || 0).toFixed(2)
})
/** 已选组合的协议价合计，没填就取组合默认价 */
const pkgItemsSum = computed(() => {"""),
 # 7) 模板：选择器加重复校验
 ("""              <ComboPickerPanel ref="pkgPickRef" :visible="true" :fill="true"
                :already-codes="pickAlready" :initial-basket="pickBasket" :sex-flag="pkgPickSex"
                :load-combos="loadPickSource" @change="onPickChange" />""",
  """              <ComboPickerPanel ref="pkgPickRef" :visible="true" :fill="true"
                :already-codes="pickAlready" :initial-basket="pickBasket" :sex-flag="pkgPickSex"
                :dup-check="true" :dup-extra="pkgDupExtra"
                :load-combos="loadPickSource" @change="onPickChange" />"""),
 # 8) 模板：表单加原价字段 + 协议单价手工标记
 ("""              <div class="f"><label>协议单价（元）<i>*</i></label><input v-model="pkgForm.price" placeholder="0.00" /></div>""",
  """              <div class="f"><label>原价（元）</label><input :value="pkgOrigSum" readonly title="各组合原价（标准价）合计" /></div>
              <div class="f">
                <label>协议单价（元）<i>*</i></label>
                <input v-model="pkgForm.price" placeholder="0.00" @input="pkgPriceManual = true"
                  :title="pkgPriceManual ? '已手工填写，不再跟随明细自动合计' : '默认=各组合协议单价相加，改动后不再自动跟随'" />
                <em class="fhint">{{ pkgPriceManual ? '手工填写，不再自动合计' : '默认按各组合协议单价相加' }}</em>
              </div>"""),
 # 9) 模板：sect 文案
 ("""            <div class="sect">套餐明细（组合项目） <span class="sect-n">已选 {{ (pkgForm.items || []).length }} 个组合 · 原价合计 ¥{{ pkgItemsSum }}</span></div>""",
  """            <div class="sect">套餐明细（组合项目） <span class="sect-n">已选 {{ (pkgForm.items || []).length }} 个组合 · 原价 ¥{{ pkgOrigSum }} · 协议价合计 ¥{{ pkgItemsSum }}</span></div>"""),
 ("""            <div class="sect">已选组合 <span class="sect-n">{{ (pkgForm.items || []).length }} 个 · 协议价合计 ¥{{ pkgItemsSum }}</span></div>""",
  """            <div class="sect">已选组合 <span class="sect-n">{{ (pkgForm.items || []).length }} 个 · 原价 ¥{{ pkgOrigSum }} · 协议价合计 ¥{{ pkgItemsSum }}</span></div>"""),
 # 10) 模板：明细表加原价列
 ("""                <tr><th style="width:104px">组合编码</th><th>组合名称</th><th style="width:110px">执行科室</th><th class="num" style="width:120px">协议单价（元）</th><th style="width:52px"></th></tr>""",
  """                <tr><th style="width:104px">组合编码</th><th>组合名称</th><th style="width:110px">执行科室</th><th class="num" style="width:96px">原价（元）</th><th class="num" style="width:130px">协议单价（元）</th><th style="width:52px"></th></tr>"""),
 ("""                  <td class="muted">{{ c.dept || '—' }}</td>
                  <td class="num"><input v-model="pkgForm.prices[c.code]" class="pin" type="number" min="0" step="0.01" :placeholder="String(c.price)" /></td>""",
  """                  <td class="muted">{{ c.dept || '—' }}</td>
                  <td class="num">{{ money(c.std) }}</td>
                  <td class="num">
                    <input v-model="pkgForm.prices[c.code]" class="pin" type="number" min="0" step="0.01"
                      :placeholder="String(c.def)" @input="pkgPriceManual = true" />
                    <em class="srcp" v-if="c.sumItem > 0">单项相加 ¥{{ money(c.sumItem) }}</em>
                  </td>"""),
 # 11) 新套餐/编辑套餐 重置手工标记
 ("""  pkgForm.value = { code: '', name: '', price: '', target: '不限', status: '启用', post: '', desc: '', items: [], prices: {}, comboCodes: [] }""",
  """  pkgForm.value = { code: '', name: '', price: '', target: '不限', status: '启用', post: '', desc: '', items: [], prices: {}, comboCodes: [] }
  pkgPriceManual.value = false"""),
 ("""    pkgForm.value = { ...p, items: codes, prices, comboCodes: [...codes] }""",
  """    pkgForm.value = { ...p, items: codes, prices, comboCodes: [...codes] }
    pkgPriceManual.value = true"""),
 # 12) 重复校验额外组合
 ("""const pickAlready = computed(() => (pkgForm.value?.items || []))""",
  """const pickAlready = computed(() => (pkgForm.value?.items || []))
/** 重复明细校验时，套餐里已添加的组合也要比对 */
const pkgDupExtra = computed(() => (pkgForm.value?.items || []).map((c) => ({
  comboCode: String(c), comboName: comboByCode.value.get(String(c))?.comboName || String(c)
})))"""),
])

# ---------------- 现场登记：选择器同步重复校验 ----------------
P3 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\OnsiteRegisterV2.vue'
patch(P3, [
 ("""        <ComboPickerPanel ref="pickerPanel" :visible="pickerVisible" :already-codes="addedCodes"
          :sex-flag="form.sexFlag" fill @confirm="onPickerConfirm" />""",
  """        <ComboPickerPanel ref="pickerPanel" :visible="pickerVisible" :already-codes="addedCodes"
          :sex-flag="form.sexFlag" fill :dup-check="true" @confirm="onPickerConfirm" />"""),
])
