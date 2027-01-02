$ErrorActionPreference = 'Stop'
$b = 'http://127.0.0.1:8079'
$login = Invoke-RestMethod "$b/admin/auth/login" -Method Post -ContentType 'application/json' -Body ([Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}'))
$h = @{ Authorization = "Bearer $($login.data.accessToken)" }
function POST { param($u, $o)
  $bytes = [Text.Encoding]::UTF8.GetBytes(($o | ConvertTo-Json -Depth 6 -Compress))
  try { return Invoke-RestMethod "$b$u" -Method Post -Headers $h -ContentType 'application/json; charset=utf-8' -Body $bytes }
  catch { return [pscustomobject]@{ code = 'EX'; msg = $_.Exception.Message } }
}
function GET { param($u)
  try { return Invoke-RestMethod "$b$u" -Headers $h } catch { return [pscustomobject]@{ code = 'EX'; msg = $_.Exception.Message } }
}
function J($r) { return ($r | ConvertTo-Json -Depth 6 -Compress) }

Write-Output '--- 1 生成工单（30 天）'
$g = POST '/admin/v2/device-ops/workorder/generate' @{ days = 30 }
Write-Output (J $g)
Write-Output '--- 2 再生成一次（幂等）'
Write-Output (J (POST '/admin/v2/device-ops/workorder/generate' @{ days = 30 }))
Write-Output '--- 3 工单列表'
$l = GET '/admin/v2/device-ops/workorder/list?page=1&size=20'
Write-Output ("total=$($l.data.total)")
$l.data.list | ForEach-Object { Write-Output ("  {0} | {1} | {2} | {3} | 逾期 {4} 天 | {5}" -f $_.orderNo, $_.deviceName, $_.orderType, $_.planDate, $_.overdueDays, $_.status) }

$first = $l.data.list[0]
$second = $l.data.list[1]
Write-Output '--- 4 完成第一张工单（合格）'
Write-Output (J (POST '/admin/v2/device-ops/workorder/complete' @{ orderId = $first.orderId; recordDate = '2027-01-02'; operator = 'admin'; certificateNo = 'CERT-2027-001'; result = '合格'; cost = 800; remark = '年度校准' }))
Write-Output '--- 5 重复完成'
Write-Output (J (POST '/admin/v2/device-ops/workorder/complete' @{ orderId = $first.orderId }))
Write-Output '--- 6 完成第二张（不合格 → 设备转维修中）'
Write-Output (J (POST '/admin/v2/device-ops/workorder/complete' @{ orderId = $second.orderId; recordDate = '2027-01-02'; operator = 'admin'; result = '不合格'; remark = '精度超差待修' }))
Write-Output '--- 7 看板'
Write-Output (J (GET '/admin/v2/device-ops/overview'))
Write-Output '--- 8 设备台账状态'
& 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --password='Hms@123456' --database=hms --default-character-set=utf8mb4 -e "SELECT device_code,device_name,status,last_calibrate_date,next_calibrate_date,last_maintain_date,next_maintain_date FROM pe_device;" 2>&1 | Select-Object -Last 5

Write-Output '--- 9 缺设备停机'
Write-Output (J (POST '/admin/v2/device-ops/downtime/save' @{ reason = '测试' }))
Write-Output '--- 10 缺原因'
Write-Output (J (POST '/admin/v2/device-ops/downtime/save' @{ deviceId = $first.deviceId }))
Write-Output '--- 11 登记停机（进行中）'
$d1 = POST '/admin/v2/device-ops/downtime/save' @{ deviceId = $first.deviceId; startTime = '2027-01-02 08:30'; reason = '光路故障'; affectedItems = '肝功能,肾功能'; impact = '当日生化项目顺延 2 小时' ; operator = 'admin' }
Write-Output (J $d1)
Write-Output '--- 12 停机中列表'
Write-Output (J (GET '/admin/v2/device-ops/downtime/list?activeOnly=1'))
Write-Output '--- 13 结束停机'
$dl = GET '/admin/v2/device-ops/downtime/list?activeOnly=1'
$rid = $dl.data.list[0].downtimeId
Write-Output (J (POST '/admin/v2/device-ops/downtime/end' @{ downtimeId = $rid; endTime = '2027-01-02 11:00' }))
Write-Output '--- 14 重复结束'
Write-Output (J (POST '/admin/v2/device-ops/downtime/end' @{ downtimeId = $rid }))
Write-Output '--- 15 停机列表'
$dl2 = GET '/admin/v2/device-ops/downtime/list?page=1&size=10'
Write-Output ("total=$($dl2.data.total)")
$dl2.data.list | ForEach-Object { Write-Output ("  {0} {1} {2} -> {3} 共 {4}h | {5}" -f $_.deviceCode, $_.deviceName, $_.startTime, $_.endTime, $_.hours, $_.reason) }
Write-Output '--- 16 取消工单（无待办应报错）'
Write-Output (J (POST '/admin/v2/device-ops/workorder/cancel' @{ orderId = $first.orderId; remark = 'x' }))
