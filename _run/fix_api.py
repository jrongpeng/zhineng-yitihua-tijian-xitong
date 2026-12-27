# -*- coding: utf-8 -*-
import io
p = r'D:\DownLoad\hms-frontend\hms-admin-web\src\api\index.js'
s = io.open(p, encoding='utf-8').read()

def rep(old, new, tag):
    global s
    if old not in s:
        print('MISS', tag); return
    s = s.replace(old, new, 1); print('OK  ', tag)

rep("""/**
 * 统一 API 层：所有后端接口集中定义，页面只调用语义化方法。
 * 约定：业务列表接口尚未落地时，用 fetchList 自动回落到本地演示数据，
 * 保证分页 / 筛选 / 排序 / 批量操作 / 导出等交互都可独立验证。
 */
import request from '@/utils/request'""",
    """/**
 * 统一 API 层：所有后端接口集中定义，页面只调用语义化方法。
 * 约定：列表数据一律来自后端接口，接口失败或被拦截时返回空列表，
 * 页面显示空态并在控制台留下请求告警，不再回落到任何本地演示数据。
 */
import { ElMessage } from 'element-plus'
import request from '@/utils/request'""", 'header')

rep("""/** 真实接口优先，失败或返回空时回落演示数据；统一产出 { list, total }。 */
export async function fetchList(url, params = {}, fallbackRows = []) {
  try {
    const data = await request.get(url, { params, silent: true })
    if (Array.isArray(data)) return { list: data, total: data.length }
    if (data && (data.list || data.records)) {
      const list = data.list || data.records
      // 后端暂无业务数据时仍渲染演示数据，保证交互可验证
      if (list.length || !fallbackRows.length) return { list, total: Number(data.total) || 0 }
      return fallbackPage(fallbackRows, params)
    }
    return fallbackPage(fallbackRows, params)
  } catch (e) {
    return fallbackPage(fallbackRows, params)
  }
}

/** 演示数据的本地分页、关键字过滤与排序，行为与后端分页保持一致。 */
function fallbackPage(rows, params = {}) {
  const pn = Number(params.pageNum) || 1
  const ps = Number(params.pageSize) || 10
  const ignore = new Set(['pageNum', 'pageSize', 'orderBy', 'orderType', 'sortProp', 'sortOrder', '_t'])
  let list = (rows || []).filter((row) => Object.keys(params).every((k) => {
    if (ignore.has(k)) return true
    const v = params[k]
    if (v === '' || v == null || Array.isArray(v)) return true
    if (k === 'keyword') {
      return Object.values(row).some((rv) => String(rv ?? '').includes(String(v)))
    }
    const rv = row[k]
    if (rv == null) return true
    if (typeof rv === 'number') return Number(v) === rv
    return String(rv).includes(String(v))
  }))
  const orderBy = params.orderBy || params.sortProp
  const order = params.orderType || params.sortOrder
  if (orderBy && order) {
    const desc = String(order).startsWith('desc')
    list = list.slice().sort((a, b) => {
      const x = a[orderBy], y = b[orderBy]
      const c = typeof x === 'number' && typeof y === 'number' ? x - y : String(x ?? '').localeCompare(String(y ?? ''), 'zh-CN')
      return desc ? -c : c
    })
  }
  return { list: list.slice((pn - 1) * ps, pn * ps), total: list.length }
}

/** 可选写接口：成功返回后端结果，失败返回演示成功值，不打断页面流程。 */
export async function safeCall(promise, fallback = { ok: true, demo: true }) {
  try { return await promise } catch (e) { return fallback }
}""",
    """/** 真实接口：统一产出 { list, total }；接口失败或返回空时给空列表，由页面显示空态。 */
export async function fetchList(url, params = {}, _unusedRows = []) {
  try {
    const data = await request.get(url, { params, silent: true })
    if (Array.isArray(data)) return { list: data, total: data.length }
    if (data && (data.list || data.records)) {
      const list = data.list || data.records
      return { list, total: Number(data.total) || list.length }
    }
    return { list: [], total: 0 }
  } catch (e) {
    console.warn('[fetchList] 接口不可用，返回空列表：', url, e?.message || e)
    return { list: [], total: 0 }
  }
}

/** 可选写接口：失败时提示错误并返回 null，不制造“成功”假象。 */
export async function safeCall(promise, fallback = null) {
  try {
    return await promise
  } catch (e) {
    ElMessage.error(e?.message || '操作失败：后端接口未响应')
    return fallback
  }
}""", 'fetchList/safeCall')

rep("""/** 各页面统一的列表入口（真实接口路径 + 对应演示数据由页面注入）。 */
export const listApi = (path, rows) => (params) => fetchList(path, params, rows)""",
    """/** 各页面统一的列表入口（真实接口路径；第二个参数仅为兼容旧调用保留，不再使用）。 */
export const listApi = (path, _unusedRows) => (params) => fetchList(path, params)""", 'listApi')

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('written', len(s))
