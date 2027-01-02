$ErrorActionPreference = 'Stop'
$base = 'http://127.0.0.1:8079'
$env:MYSQL_PWD = 'Hms@123456'
function Call { param($method, $path, $body, $token)
  $h = @{ Authorization = "Bearer $token" }
  $args = @{ Uri = "$base$path"; Method = $method; Headers = $h; ContentType = 'application/json; charset=utf-8' }
  if ($body) { $args.Body = [Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Depth 6 -Compress)) }
  try { return Invoke-RestMethod @args } catch {
    if ($_.ErrorDetails.Message) { return ($_.ErrorDetails.Message | ConvertFrom-Json) }
    throw
  }
}
$t = (Call 'POST' '/admin/auth/login' '{"username":"admin","password":"123456"}').data.accessToken
$bid = (& 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --database=hms -N -B -e "SELECT batch_id FROM pe_reagent_batch WHERE batch_no='B270100';")

Write-Output '--- A 盘点有差异（账面 7 → 实盘 5）'
$tk = Call 'POST' '/admin/v2/reagent-doc/take/save' @{
  takeDate = '2027-01-02'; deptName = '检验科'; operator = '陈工'
  items = @(@{ batchId = [int]$bid; realQty = 5; remark = '破损 2 盒' })
} $t
Write-Output ("orderNo=$($tk.data.orderNo) itemCount=$($tk.data.itemCount) diffCount=$($tk.data.diffCount)")
(Call 'POST' '/admin/v2/reagent-doc/take/confirm' @{ orderId = $tk.data.orderId; operator = '陈工' } $t).data | ConvertTo-Json -Compress
& 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --database=hms --default-character-set=utf8mb4 -e "SELECT batch_no,qty FROM pe_reagent_batch WHERE batch_no='B270100'; SELECT flow_type,qty,remark FROM pe_reagent_flow ORDER BY flow_id DESC LIMIT 1;" 2>$null

Write-Output '--- B 出库草稿作废'
$out = Call 'POST' '/admin/v2/reagent-doc/out/save' @{
  deptName = '检验科'; purpose = '作废测试'; items = @(@{ batchId = [int]$bid; qty = 1 })
} $t
Write-Output ("orderNo=$($out.data.orderNo)")
(Call 'POST' '/admin/v2/reagent-doc/out/cancel' @{ orderId = $out.data.orderId } $t).data | ConvertTo-Json -Compress
Write-Output '--- C 已作废再确认'
Call 'POST' '/admin/v2/reagent-doc/out/confirm' @{ orderId = $out.data.orderId } $t | ConvertTo-Json -Compress

Write-Output '--- D 三张单据清单（应各自有分页结构）'
foreach ($k in @('in', 'out', 'take')) {
  $r = Call 'GET' "/admin/v2/reagent-doc/$k/list?page=1&size=10" $null $t
  Write-Output ("$k total=$($r.data.total) rows=$($r.data.list.Count)")
}
