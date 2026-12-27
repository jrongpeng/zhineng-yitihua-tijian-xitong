# -*- coding: utf-8 -*-
import io, sys

def patch(path, pairs):
    with io.open(path, encoding='utf-8', newline='') as f:
        s = f.read()
    for old, new in pairs:
        if s.count(old) != 1:
            print('MISS/AMBIG x%d: %r' % (s.count(old), old[:70]))
            sys.exit(1)
        s = s.replace(old, new)
        print('OK:', old.splitlines()[0][:60])
    with io.open(path, 'w', encoding='utf-8', newline='') as f:
        f.write(s)
    print('WROTE', path)

P = r'D:\DownLoad\hms-frontend\hms-admin-web\src\components\reg\ComboPickerPanel.vue'
patch(P, [
 ("const emit = defineEmits(['confirm'])",
  "const emit = defineEmits(['confirm', 'change'])"),
 ("""const basketSum = computed(() => basket.value.reduce((a, b) => a + Number(b.price || 0), 0))""",
  """const basketSum = computed(() => basket.value.reduce((a, b) => a + Number(b.price || 0), 0))
// 勾选变化实时回传父组件（父页面顶部/底部「已选 N 项 · 合计」靠它刷新）
watch([basket, basketSum], () => {
  emit('change', { count: basket.value.length, sum: basketSum.value })
}, { deep: true, immediate: true })"""),
])

P2 = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\unit\UnitRegister1.vue'
patch(P2, [
 ("""const curBasket = computed(() => {
  const b = pkgPickRef.value?.basket
  return Array.isArray(b) ? b : []
})
const otherSel = computed(() => (pkgPickTab.value === 'combo' ? pickSel.item : pickSel.combo))
const pickCount = computed(() => curBasket.value.length + otherSel.value.length)
const pickSum = computed(() =>
  curBasket.value.reduce((a, c) => a + Number(c.price || 0), 0) +
  otherSel.value.reduce((a, i) => a + Number(i.price || 0), 0))""",
  """/** 当前页签在面板里的勾选：由面板 change 事件实时回传（不依赖子组件实例暴露的 ref），另一个页签暂存 pickSel */
const pickLive = reactive({ count: 0, sum: 0 })
function onPickChange(e) {
  pickLive.count = Number(e?.count || 0)
  pickLive.sum = Number(e?.sum || 0)
}
const otherSel = computed(() => (pkgPickTab.value === 'combo' ? pickSel.item : pickSel.combo))
const pickCount = computed(() => pickLive.count + otherSel.value.length)
const pickSum = computed(() => pickLive.sum + otherSel.value.reduce((a, i) => a + Number(i.price || 0), 0))"""),
 ("""                :load-combos="loadPickSource" />""",
  """                :load-combos="loadPickSource" @change="onPickChange" />"""),
 ("""async function openPkgPick(tab) {
  pickSel.combo = []
  pickSel.item = []""",
  """async function openPkgPick(tab) {
  pickSel.combo = []
  pickSel.item = []
  pickLive.count = 0
  pickLive.sum = 0"""),
])
