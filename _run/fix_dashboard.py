# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\views\Dashboard.vue'
s = io.open(p, encoding='utf-8').read()

# 1 模板：科室负载 / 现场队列 改成真实口径；建议行与页脚改为接口驱动
old_tpl = s[s.find('    <div class="grid2">'):s.find('    <div class="foot-note">')]
new_tpl = """    <div class="grid2">
      <section class="sec">
        <div class="sec-h"><h3>科室负载</h3><span class="tip">今日已录结果人数</span></div>
        <div class="sec-b">
          <div class="load">
            <div v-for="d in deptLoad" :key="d.name" class="ld">
              <span class="nm">{{ d.name }}</span>
              <div class="bar"><i :class="d.tone" :style="{ width: d.pct + '%' }"></i></div>
              <span class="num">{{ d.done }} 人</span>
            </div>
            <div v-if="!deptLoad.length" class="empty-tip">今日暂无科室录入结果</div>
          </div>
        </div>
      </section>

      <section class="sec">
        <div class="sec-h"><h3>各科室阳性提示</h3><span class="tip">今日已录结果中的阳性人数</span></div>
        <div class="sec-b">
          <div class="queue">
            <div v-for="qq in positiveByDept" :key="qq.name" class="q">
              <div class="nm">{{ qq.name }}</div>
              <div class="n">{{ qq.count }}<small>人</small></div>
            </div>
            <div v-if="!positiveByDept.length" class="empty-tip">今日暂无阳性提示</div>
          </div>
        </div>
      </section>
    </div>

    <section class="sec">
      <div class="sec-h"><h3>异常与风险</h3><span class="tip">需主任 / 总检确认</span><span class="more" @click="$router.push('/positive')">全部 ›</span></div>
      <div class="tbl">
        <div class="tr th"><span>体检号</span><span>异常项</span><span>提示</span><span>操作</span></div>
        <div v-for="r in risks" :key="r.visitNo + r.item" class="tr">
          <span>{{ r.visitNo }}</span>
          <span>{{ r.item }}</span>
          <span><i class="tg r">{{ r.lv || '阳性' }}</i></span>
          <span><span class="lnk" @click="$router.push('/positive')">处理</span></span>
        </div>
        <div v-if="!risks.length" class="empty-tip">暂无需要确认的阳性结果</div>
      </div>
    </section>

"""
s = s.replace(old_tpl, new_tpl, 1)
print('OK   template')

# 2 页脚口径说明
s = s.replace("""<div class="foot-note">当前院区：总院区　|　数据口径：今日 00:00 起　|　控制台为院区管理视角，个人待办请到「我的工作台」</div>""",
              """<div class="foot-note">数据口径：今日 00:00 起，全部来自体检业务表实时统计　|　控制台为院区管理视角，个人待办请到「我的工作台」</div>""", 1)
print('OK   foot')

# 3 脚本：整段替换为真实接口
start = s.find('<script setup>')
end = s.find('</script>') + len('</script>')
new_script = """<script setup>
import { ref, onMounted, onBeforeUnmount, nextTick } from 'vue'
import * as echarts from 'echarts'
import request from '@/utils/request'

const kpis = ref([])
const pipe = ref([])
const deptLoad = ref([])
const positiveByDept = ref([])
const risks = ref([])
const trendRef = ref()
let chart = null

const pctTone = (pct) => (pct >= 85 ? 'r' : pct >= 70 ? 'y' : 'g')
const fmt = (n) => Number(n || 0).toLocaleString('zh-CN')

async function loadDashboard() {
  const d = await request.get('/admin/flow/dashboard', { silent: true })
  // KPI
  kpis.value = [
    { k: '今日登记', v: fmt(d.todayRegister), m: `今日到检 <em>${fmt(d.todayArrived)}</em> 人`, tone: 'g' },
    { k: '在检中', v: fmt(d.inExam), m: `已登记未开始 <em>${fmt(d.registered)}</em> 人`, tone: 'b' },
    { k: '待总检', v: fmt(d.waitChief), m: `预总检 <em>${fmt(d.preChief)}</em> · 总检 <em>${fmt(d.chief)}</em>`, tone: 'y' },
    { k: '待总审', v: fmt(d.audit), m: '总检完成后进入总审', tone: 'v' },
    { k: '报告已出', v: fmt(d.reportIssued), m: `可发放 <em>${fmt(d.reportReady)}</em> 份`, tone: 'g' },
    { k: '今日阳性', v: fmt((d.risks || []).length), m: '科室录入结果为阳性', tone: 'r' }
  ]
  // 全链路
  pipe.value = [
    { n: fmt(d.registered), l: '已登记' },
    { n: fmt(d.inExam), l: '在检中' },
    { n: fmt(d.waitChief), l: '待总检', warn: true },
    { n: fmt(d.audit), l: '待总审' },
    { n: fmt(d.reportIssued), l: '报告已出' }
  ]
  // 科室负载
  const loads = (d.deptLoad || []).map((x) => ({ name: x.name, done: Number(x.done || 0) }))
  const max = Math.max(1, ...loads.map((x) => x.done))
  deptLoad.value = loads.map((x) => {
    const pct = Math.round((x.done / max) * 100)
    return { ...x, pct, tone: pctTone(pct) }
  })
  positiveByDept.value = (d.positiveByDept || []).map((x) => ({ name: x.name, count: Number(x.count || 0) }))
  risks.value = (d.risks || []).map((x) => ({ visitNo: x.visitNo || '—', item: x.item || '—', lv: x.lv || '' }))
  // 趋势图
  const t = d.trend || []
  renderChart(t.map((x) => String(x.date || '').slice(5)), t.map((x) => Number(x.reg || 0)), t.map((x) => Number(x.arr || 0)))
}

function renderChart(labels, reg, arr) {
  if (!trendRef.value) return
  if (!chart) chart = echarts.init(trendRef.value)
  chart.setOption({
    grid: { left: 38, right: 18, top: 22, bottom: 28 },
    tooltip: { trigger: 'axis' },
    xAxis: {
      type: 'category', boundaryGap: false, data: labels,
      axisLine: { lineStyle: { color: '#e3ebe7' } },
      axisTick: { show: false },
      axisLabel: { color: '#8fa39b', fontSize: 10 }
    },
    yAxis: {
      type: 'value',
      splitLine: { lineStyle: { color: '#eef3f0' } },
      axisLabel: { color: '#8fa39b', fontSize: 10 }
    },
    series: [
      {
        name: '登记', type: 'line', smooth: true, symbolSize: 5, data: reg,
        itemStyle: { color: '#0e8f6e' }, lineStyle: { width: 2.2 },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(14,143,110,.22)' },
            { offset: 1, color: 'rgba(14,143,110,0)' }
          ])
        }
      },
      {
        name: '到检', type: 'line', smooth: true, symbolSize: 5, data: arr,
        itemStyle: { color: '#2c7be5' }, lineStyle: { width: 2.2 }
      }
    ]
  }, true)
}

onMounted(async () => {
  await nextTick()
  try {
    await loadDashboard()
  } catch (e) {
    kpis.value = []
    pipe.value = []
    deptLoad.value = []
    positiveByDept.value = []
    risks.value = []
  }
  window.addEventListener('resize', resize)
})
function resize() { chart?.resize() }
onBeforeUnmount(() => { window.removeEventListener('resize', resize); chart?.dispose() })
</script>"""
s = s[:start] + new_script + s[end:]
print('OK   script')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
