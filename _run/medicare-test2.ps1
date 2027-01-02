# N5 医保 MOCK 通道上传 + 列表筛选回归
$base = 'http://127.0.0.1:8079'
function Login {
  $b = [Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}')
  (Invoke-RestMethod -Uri "$base/admin/auth/login" -Method Post -Body $b -ContentType 'application/json; charset=utf-8').data.accessToken
}
function Get2 { param($u) Invoke-RestMethod -Uri "$base$u" -Headers @{ Authorization = "Bearer $tok" } }
function Post2 { param($u, $obj)
  $json = if ($obj -is [string]) { $obj } else { $obj | ConvertTo-Json -Depth 8 -Compress }
  $bytes = [Text.Encoding]::UTF8.GetBytes($json)
  try { Invoke-RestMethod -Uri "$base$u" -Method Post -Body $bytes -ContentType 'application/json; charset=utf-8' -Headers @{ Authorization = "Bearer $tok" } }
  catch { $m = $_.ErrorDetails.Message; if (-not $m) { $m = $_.Exception.Message }; [pscustomobject]@{ code = 'HTTP'; message = $m } }
}
$tok = Login

'--- 1. 参数切到 MOCK ---'
$p1 = Post2 '/admin/v2/param/save' @{ key = 'medicare.adapter'; value = 'MOCK' }
"save adapter code=$($p1.code) value=$($p1.data.value) refreshed=$($p1.data.refreshed)"
$sm = Get2 '/admin/v2/medicare-settle/summary'; "summary adapter=$($sm.data.adapter)"

'--- 2. 新建结算单（居民医保 / 全部未映射项目 → 全自付）---'
$items = @(
  @{ itemCode = '001666'; itemName = '既往史'; amount = 10 },
  @{ itemCode = '000034'; itemName = '裸眼视力（左）'; amount = 30 }
)
$sv = Post2 '/admin/v2/medicare-settle/settle/save' @{ visitNo = 'V20270102N5002'; peNo = 'TJ202701020100'; personName = '李居民'; insuranceType = 'RESIDENT'; items = $items; operator = 'admin'; remark = 'MOCK 回归' }
$sid2 = $sv.data.id
"code=$($sv.code) no=$($sv.data.settleNo) total=$($sv.data.totalAmount) fund=$($sv.data.fundAmount) self=$($sv.data.selfAmount)"

'--- 3. 上传（MOCK 应写回执）---'
$up = Post2 '/admin/v2/medicare-settle/settle/upload' @{ settleId = $sid2 }
"code=$($up.code) adapter=$($up.data.adapter) receipt=$($up.data.receiptNo) status=$($up.data.uploadStatus) mock=$($up.data.mock)"
$dt = Get2 "/admin/v2/medicare-settle/settle/detail?id=$sid2"
"详情：upload=$($dt.data.uploadStatus) receipt=$($dt.data.receiptNo) adapter=$($dt.data.adapterCode) time=$($dt.data.uploadTime)"

'--- 4. 重复上传应被拦 ---'
$up2 = Post2 '/admin/v2/medicare-settle/settle/upload' @{ settleId = $sid2 }
"code=$($up2.code) msg=$($up2.message)"

'--- 5. 已上传成功不能改 ---'
$sv2 = Post2 '/admin/v2/medicare-settle/settle/save' @{ id = $sid2; visitNo = 'V20270102N5002'; items = $items; operator = 'admin' }
"code=$($sv2.code) msg=$($sv2.message)"

'--- 6. 列表筛选 ---'
$l1 = Get2 '/admin/v2/medicare-settle/settle/list?page=1&size=10'
"全部 total=$($l1.data.total) 首条=$($l1.data.list[0].settleNo)/$($l1.data.list[0].personName)/upload=$($l1.data.list[0].uploadStatus)"
$l2 = Get2 '/admin/v2/medicare-settle/settle/list?uploadStatus=2&page=1&size=10'
"上传成功 total=$($l2.data.total)"
$l3 = Get2 '/admin/v2/medicare-settle/settle/list?status=2&page=1&size=10'
"已作废 total=$($l3.data.total)"
$l4 = Get2 '/admin/v2/medicare-settle/settle/list?keyword=李居民&page=1&size=10'
"姓名检索 total=$($l4.data.total)"

'--- 7. 参数还原 NONE，并统计收尾 ---'
$p2 = Post2 '/admin/v2/param/save' @{ key = 'medicare.adapter'; value = 'NONE' }
"恢复 adapter=$($p2.data.value)"
$sm2 = Get2 '/admin/v2/medicare-settle/summary'
$sm2.data | ConvertTo-Json -Compress
