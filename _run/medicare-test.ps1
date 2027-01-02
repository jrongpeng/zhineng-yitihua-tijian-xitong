# N5 医保结算接口回归：目录映射 / 试算 / 保存 / 上传 / 拒付 / 作废
$ErrorActionPreference = 'Continue'
$base = 'http://127.0.0.1:8079'
function Login {
  $b = [Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}')
  $r = Invoke-RestMethod -Uri "$base/admin/auth/login" -Method Post -Body $b -ContentType 'application/json; charset=utf-8'
  return $r.data.accessToken
}
function Get2 { param($u)
  return Invoke-RestMethod -Uri "$base$u" -Headers @{ Authorization = "Bearer $tok" }
}
function Post2 { param($u, $obj)
  $json = if ($obj -is [string]) { $obj } else { $obj | ConvertTo-Json -Depth 8 -Compress }
  $bytes = [Text.Encoding]::UTF8.GetBytes($json)
  try {
    return Invoke-RestMethod -Uri "$base$u" -Method Post -Body $bytes -ContentType 'application/json; charset=utf-8' -Headers @{ Authorization = "Bearer $tok" }
  } catch {
    $msg = $_.ErrorDetails.Message
    if (-not $msg) { $msg = $_.Exception.Message }
    return [pscustomobject]@{ code = 'HTTP'; message = $msg }
  }
}
$tok = Login
"token ok"

"" ; '--- 1. 目录映射清单 ---'
$c = Get2 '/admin/v2/medicare-settle/catalog/list?page=1&size=5'
"total=$($c.data.total) first=$($c.data.list[0].itemCode)/$($c.data.list[0].ybCategory)/limit=$($c.data.list[0].limitPrice)"

"" ; '--- 2. 新增一条目录映射（乙类 20%，限价 50）---'
$save = Post2 '/admin/v2/medicare-settle/catalog/save' @{ itemCode = '001179'; ybCode = '310300002'; ybName = '眼科检查（乙）'; ybCategory = '乙'; selfRatio = 20; limitPrice = 50; operator = 'admin'; remark = '回归测试' }
if ($save.code -eq '0') { "重复映射被拦：$($save.message)" } else { "save code=$($save.code) msg=$($save.message)" }
$save2 = Post2 '/admin/v2/medicare-settle/catalog/save' @{ itemCode = 'TJ500952'; itemName = '高危型'; ybCode = '270300001'; ybName = '病毒检测'; ybCategory = '丙'; selfRatio = 0; limitPrice = 80; operator = 'admin'; remark = '回归测试' }
"新增 id=$($save2.data.id) code=$($save2.code)"

"" ; '--- 3. 未匹配项目 ---'
$un = Get2 '/admin/v2/medicare-settle/catalog/unmatched?page=1&size=3'
"未匹配 total=$($un.data.total) 样例=$($un.data.list[0].itemCode)/$($un.data.list[0].itemName)"

"" ; '--- 4. 试算：甲类 10 + 乙类 30(限价20,10%) + 丙类 100 ---'
$items = @(
  @{ itemCode = '001666'; itemName = '既往史'; amount = 10 },
  @{ itemCode = '001190'; itemName = '病史'; amount = 30 },
  @{ itemCode = 'TJ500952'; itemName = '高危型'; amount = 100 }
)
$pv = Post2 '/admin/v2/medicare-settle/settle/preview' @{ items = $items }
"total=$($pv.data.totalAmount) yb=$($pv.data.ybAmount) fund=$($pv.data.fundAmount) self=$($pv.data.selfAmount)"
foreach ($it in $pv.data.items) { "  $($it.itemName) 金额$($it.amount) 类别$($it.ybCategory) 纳入$($it.ybAmount) 统筹$($it.fundAmount) 自付$($it.selfAmount) matched=$($it.matched)" }

"" ; '--- 5. 保存结算单 ---'
$sv = Post2 '/admin/v2/medicare-settle/settle/save' @{ visitNo = 'V20270102N5001'; peNo = 'TJ202701020099'; personName = '张医保'; idCardNo = '330101199001011234'; insuranceType = 'EMPLOYEE'; insuranceNo = 'YB33010012345'; items = $items; operator = 'admin'; remark = '回归测试' }
"code=$($sv.code) settleNo=$($sv.data.settleNo) total=$($sv.data.totalAmount) fund=$($sv.data.fundAmount) self=$($sv.data.selfAmount)"
$sid = $sv.data.id

"" ; '--- 6. 详情 ---'
$dt = Get2 "/admin/v2/medicare-settle/settle/detail?id=$sid"
"头：$($dt.data.settleNo) 状态$($dt.data.status) 上传$($dt.data.uploadStatus) 明细 $($dt.data.items.Count) 行"

"" ; '--- 7. 上传（adapter=NONE 应明确未就绪）---'
$up = Post2 '/admin/v2/medicare-settle/settle/upload' @{ settleId = $sid }
"code=$($up.code) adapter=$($up.data.adapter) msg=$($up.message)"

"" ; '--- 8. 拒付登记 + 处理 ---'
$rj = Post2 '/admin/v2/medicare-settle/reject/save' @{ settleId = $sid; rejectCode = 'YB-001'; rejectReason = '超限价项目未备案'; rejectAmount = 8; operator = 'admin' }
$rid = $rj.data.id
$rh = Post2 '/admin/v2/medicare-settle/reject/handle' @{ id = $rid; handleStatus = 1; handler = 'admin'; handleNote = '已补齐备案材料' }
$rl = Get2 '/admin/v2/medicare-settle/reject/list?page=1&size=5'
"拒付 id=$rid handle=$($rh.code) 台账 total=$($rl.data.total) 首条 $($rl.data.list[0].rejectReason)/$($rl.data.list[0].handleStatus)"

"" ; '--- 9. 作废 ---'
$cn = Post2 '/admin/v2/medicare-settle/settle/cancel' @{ id = $sid; reason = '回归测试作废' }
"cancel code=$($cn.code)"
$dt2 = Get2 "/admin/v2/medicare-settle/settle/detail?id=$sid"
"作废后 status=$($dt2.data.status) reason=$($dt2.data.voidReason)"

"" ; '--- 10. 汇总 ---'
$sm = Get2 '/admin/v2/medicare-settle/summary'
$sm.data | ConvertTo-Json -Compress
