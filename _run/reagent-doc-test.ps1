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
$login = Call 'POST' '/admin/auth/login' '{"username":"admin","password":"123456"}'
$t = $login.data.accessToken
Write-Output '--- 1 summary'
(Call 'GET' '/admin/v2/reagent-doc/summary' $null $t).data | ConvertTo-Json -Compress

Write-Output '--- 2 缺供应商'
Call 'POST' '/admin/v2/reagent-doc/in/save' @{ items = @(@{ reagentId = 1; batchNo = 'X1'; expireDate = '2027-12-31'; qty = 1 }) } $t | ConvertTo-Json -Compress

Write-Output '--- 3 建入库单'
$in = Call 'POST' '/admin/v2/reagent-doc/in/save' @{
  inType = 'PURCHASE'; supplier = '国药控股浙江'; invoiceNo = 'HG-2027-0102'; operator = '陈工'
  remark = '1 月常规采购'
  items = @(
    @{ reagentId = 1; batchNo = 'B270100'; productionDate = '2026-12-20'; expireDate = '2027-12-19'; qty = 10; unitPrice = 260 },
    @{ reagentId = 2; batchNo = 'U270100'; productionDate = '2026-12-25'; expireDate = '2027-10-24'; qty = 6; unitPrice = 180 }
  )
} $t
$in | ConvertTo-Json -Depth 4 -Compress
$inId = $in.data.orderId

Write-Output '--- 4 入库单详情'
$d = Call 'GET' "/admin/v2/reagent-doc/in/detail?id=$inId" $null $t
Write-Output ("orderNo=$($d.data.orderNo) totalQty=$($d.data.totalQty) totalAmount=$($d.data.totalAmount) items=$($d.data.items.Count)")

Write-Output '--- 5 确认入库'
(Call 'POST' '/admin/v2/reagent-doc/in/confirm' @{ orderId = $inId; operator = '陈工' } $t).data | ConvertTo-Json -Compress
Write-Output '--- 6 重复确认'
Call 'POST' '/admin/v2/reagent-doc/in/confirm' @{ orderId = $inId } $t | ConvertTo-Json -Compress

Write-Output '--- 7 批号库存'
& 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --database=hms --default-character-set=utf8mb4 -e "SELECT batch_id,batch_no,qty,in_qty,out_qty FROM pe_reagent_batch WHERE batch_no IN ('B270100','U270100'); SELECT flow_type,qty FROM pe_reagent_flow ORDER BY flow_id DESC LIMIT 2;" 2>$null

Write-Output '--- 8 出库超库存'
$bid = (& 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --database=hms --default-character-set=utf8mb4 -N -B -e "SELECT batch_id FROM pe_reagent_batch WHERE batch_no='B270100';" 2>$null)
Call 'POST' '/admin/v2/reagent-doc/out/save' @{ deptName = '检验科'; purpose = '生化日检'; items = @(@{ batchId = [int]$bid; qty = 99 }) } $t | ConvertTo-Json -Compress

Write-Output '--- 9 建出库单并确认'
$out = Call 'POST' '/admin/v2/reagent-doc/out/save' @{
  outType = 'USE'; deptName = '检验科'; purpose = '生化日检'; operator = '陈工'
  items = @(@{ batchId = [int]$bid; qty = 3; remark = '1 月首周' })
} $t
Write-Output ("orderNo=$($out.data.orderNo) id=$($out.data.orderId)")
(Call 'POST' '/admin/v2/reagent-doc/out/confirm' @{ orderId = $out.data.orderId; operator = '陈工' } $t).data | ConvertTo-Json -Compress
& 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --database=hms --default-character-set=utf8mb4 -e "SELECT batch_no,qty,out_qty FROM pe_reagent_batch WHERE batch_no='B270100';" 2>$null

Write-Output '--- 10 使用登记（批号-体检号）'
(Call 'POST' '/admin/v2/reagent-doc/usage/save' @{ batchId = [int]$bid; peNo = 'TJ202612290010'; itemCode = 'SXGN'; itemName = '肾功能'; deviceCode = 'SB0001'; itemName2 = '' } $t).data | ConvertTo-Json -Compress
Write-Output '--- 11 重复登记同一体检号同项目'
(Call 'POST' '/admin/v2/reagent-doc/usage/save' @{ batchId = [int]$bid; peNo = 'TJ202612290010'; itemCode = 'SXGN'; itemName = '肾功能' } $t).data | ConvertTo-Json -Compress

Write-Output '--- 12 按批号追溯'
$tr = Call 'GET' '/admin/v2/reagent-doc/trace?batchNo=B270100' $null $t
Write-Output ("reagent=$($tr.data.reagentName) batchQty=$($tr.data.qty) usageCount=$($tr.data.usageCount) affectedPeCount=$($tr.data.affectedPeCount) peNos=$($tr.data.affectedPeNos -join ',')")

Write-Output '--- 13 盘点（自动按在库批次）'
$tk = Call 'POST' '/admin/v2/reagent-doc/take/save' @{ auto = $true; takeDate = '2027-01-02'; deptName = '检验科'; operator = '陈工' } $t
Write-Output ("orderNo=$($tk.data.orderNo) itemCount=$($tk.data.itemCount) diffCount=$($tk.data.diffCount)")
Write-Output '--- 14 确认盘点'
(Call 'POST' '/admin/v2/reagent-doc/take/confirm' @{ orderId = $tk.data.orderId; operator = '陈工' } $t).data | ConvertTo-Json -Compress
Write-Output '--- 15 重复确认盘点'
Call 'POST' '/admin/v2/reagent-doc/take/confirm' @{ orderId = $tk.data.orderId } $t | ConvertTo-Json -Compress

Write-Output '--- 16 作废已确认出库单'
Call 'POST' '/admin/v2/reagent-doc/out/cancel' @{ orderId = $out.data.orderId } $t | ConvertTo-Json -Compress
