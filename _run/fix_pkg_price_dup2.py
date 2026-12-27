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

P2 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\unit\UnitRegister1.vue'
patch(P2, [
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
 ("""  if (!items.includes(cb.comboCode)) items.push(cb.comboCode)
  if (prices[cb.comboCode] == null) prices[cb.comboCode] = Number(cb.price || 0)""",
  """  if (!items.includes(cb.comboCode)) items.push(cb.comboCode)
  if (prices[cb.comboCode] == null) prices[cb.comboCode] = comboDefaultPrice(comboByCode.value.get(String(cb.comboCode)) || cb)"""),
 ("""    if (f.prices?.[code] == null) (f.prices || (f.prices = {}))[code] = Number(comboByCode.value.get(String(code))?.price || 0)""",
  """    if (f.prices?.[code] == null) (f.prices || (f.prices = {}))[code] = comboDefaultPrice(comboByCode.value.get(String(code)))"""),
 ("""    codes.forEach((c) => { prices[c] = Number(p.itemPrices?.[c] ?? comboByCode.value.get(c)?.price ?? 0) })""",
  """    codes.forEach((c) => {
      const saved = p.itemPrices?.[c]
      prices[c] = saved != null ? Number(saved) : comboDefaultPrice(comboByCode.value.get(String(c)))
    })"""),
 ("""    f.prices = Object.fromEntries(combos.map((c) => [c, Number(comboByCode.value.get(c)?.price || 0)]))""",
  """    f.prices = Object.fromEntries(combos.map((c) => [c, comboDefaultPrice(comboByCode.value.get(String(c)))]))"""),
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
 ("""              <ComboPickerPanel ref="pkgPickRef" :visible="true" :fill="true"
                :already-codes="pickAlready" :initial-basket="pickBasket" :sex-flag="pkgPickSex"
                :load-combos="loadPickSource" @change="onPickChange" />""",
  """              <ComboPickerPanel ref="pkgPickRef" :visible="true" :fill="true"
                :already-codes="pickAlready" :initial-basket="pickBasket" :sex-flag="pkgPickSex"
                :dup-check="true" :dup-extra="pkgDupExtra"
                :load-combos="loadPickSource" @change="onPickChange" />"""),
 ("""              <div class="f"><label>协议单价（元）<i>*</i></label><input v-model="pkgForm.price" placeholder="0.00" /></div>""",
  """              <div class="f"><label>原价（元）</label><input :value="pkgOrigSum" readonly title="各组合原价（标准价）合计" /></div>
              <div class="f">
                <label>协议单价（元）<i>*</i></label>
                <input v-model="pkgForm.price" placeholder="0.00" @input="pkgPriceManual = true"
                  :title="pkgPriceManual ? '已手工填写，不再跟随明细自动合计' : '默认=各组合协议单价相加，改动后不再自动跟随'" />
                <em class="fhint">{{ pkgPriceManual ? '手工填写，不再自动合计' : '默认按各组合协议单价相加' }}</em>
              </div>"""),
 ("""            <div class="sect">套餐明细（组合项目） <span class="sect-n">已选 {{ (pkgForm.items || []).length }} 个组合 · 原价合计 ¥{{ pkgItemsSum }}</span></div>""",
  """            <div class="sect">套餐明细（组合项目） <span class="sect-n">已选 {{ (pkgForm.items || []).length }} 个组合 · 原价 ¥{{ pkgOrigSum }} · 协议价合计 ¥{{ pkgItemsSum }}</span></div>"""),
 ("""                <tr><th style="width:104px">组合编码</th><th>组合名称</th><th style="width:110px">执行科室</th><th class="num" style="width:120px">协议单价（元）</th><th style="width:52px"></th></tr>""",
  """                <tr><th style="width:104px">组合编码</th><th>组合名称</th><th style="width:110px">执行科室</th><th class="num" style="width:96px">原价（元）</th><th class="num" style="width:132px">协议单价（元）</th><th style="width:52px"></th></tr>"""),
 ("""                  <td class="muted">{{ c.dept || '—' }}</td>
                  <td class="num"><input v-model="pkgForm.prices[c.code]" class="pin" type="number" min="0" step="0.01" :placeholder="String(c.price)" /></td>""",
  """                  <td class="muted">{{ c.dept || '—' }}</td>
                  <td class="num">{{ money(c.std) }}</td>
                  <td class="num">
                    <input v-model="pkgForm.prices[c.code]" class="pin" type="number" min="0" step="0.01"
                      :placeholder="String(c.def)" @input="pkgPriceManual = true" />
                    <em class="srcp" v-if="c.sumItem > 0">单项相加 ¥{{ money(c.sumItem) }}</em>
                  </td>"""),
 ("""  pkgForm.value = { code: '', name: '', price: '', target: '不限', status: '启用', post: '', desc: '', items: [], prices: {}, comboCodes: [] }""",
  """  pkgForm.value = { code: '', name: '', price: '', target: '不限', status: '启用', post: '', desc: '', items: [], prices: {}, comboCodes: [] }
  pkgPriceManual.value = false"""),
 ("""    pkgForm.value = { ...p, items: codes, prices, comboCodes: [...codes] }""",
  """    pkgForm.value = { ...p, items: codes, prices, comboCodes: [...codes] }
    pkgPriceManual.value = true"""),
 ("""const pickAlready = computed(() => (pkgForm.value?.items || []))""",
  """const pickAlready = computed(() => (pkgForm.value?.items || []))
/** 重复明细校验时，套餐里已添加的组合也要比对 */
const pkgDupExtra = computed(() => (pkgForm.value?.items || []).map((c) => ({
  comboCode: String(c), comboName: comboByCode.value.get(String(c))?.comboName || String(c)
})))"""),
])

P3 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\register\OnsiteRegisterV2.vue'
patch(P3, [
 ("""        <ComboPickerPanel ref="pickerPanel" :visible="pickerVisible" :already-codes="addedCodes"
          :sex-flag="form.sexFlag" fill @confirm="onPickerConfirm" />""",
  """        <ComboPickerPanel ref="pickerPanel" :visible="pickerVisible" :already-codes="addedCodes"
          :sex-flag="form.sexFlag" fill :dup-check="true" @confirm="onPickerConfirm" />"""),
])
