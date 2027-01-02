$ErrorActionPreference = 'Stop'
$b = 'http://127.0.0.1:8079'
$login = Invoke-RestMethod "$b/admin/auth/login" -Method Post -ContentType 'application/json' -Body ([Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}'))
$h = @{ Authorization = "Bearer $($login.data.accessToken)" }

function POST { param($u, $o)
  $json = $o | ConvertTo-Json -Depth 6 -Compress
  $bytes = [Text.Encoding]::UTF8.GetBytes($json)
  try {
    $r = Invoke-RestMethod "$b$u" -Method Post -Headers $h -ContentType 'application/json; charset=utf-8' -Body $bytes
    return $r
  } catch {
    return [pscustomobject]@{ code = 'EX'; msg = $_.Exception.Message }
  }
}
function GET { param($u)
  try { return Invoke-RestMethod "$b$u" -Headers $h } catch { return [pscustomobject]@{ code = 'EX'; msg = $_.Exception.Message } }
}
function J($r) { return ($r | ConvertTo-Json -Depth 6 -Compress) }

Write-Output '--- 1 EQA 满意（target 5.5 / my 5.7 / sd 0.2 / tea 10）'
$r1 = POST '/admin/v2/qc/eqa/save' @{ itemName='葡萄糖'; itemCode='GLU'; deptName='生化'; provider='省临检中心'; batchYear=2027; roundNo='1'; sampleNo='EQA-2027-1-01'; targetValue=5.5; sdValue=0.2; myValue=5.7; tea=10; reportDate='2027-12-20' }
Write-Output (J $r1)

Write-Output '--- 2 EQA 不满意（my 7.0）'
$r2 = POST '/admin/v2/qc/eqa/save' @{ itemName='葡萄糖'; itemCode='GLU'; deptName='生化'; provider='省临检中心'; batchYear=2027; roundNo='1'; sampleNo='EQA-2027-1-02'; targetValue=5.5; sdValue=0.2; myValue=7.0; tea=10 }
Write-Output (J $r2)

Write-Output '--- 3 重复批次样本'
$r3 = POST '/admin/v2/qc/eqa/save' @{ itemName='葡萄糖'; provider='省临检中心'; batchYear=2027; roundNo='1'; sampleNo='EQA-2027-1-01'; targetValue=5.5; myValue=5.6; tea=10 }
Write-Output (J $r3)

Write-Output '--- 4 无靶值 → 待评价'
$r4 = POST '/admin/v2/qc/eqa/save' @{ itemName='糖化血红蛋白'; provider='省临检中心'; batchYear=2027; roundNo='2'; sampleNo='EQA-2027-2-05' }
Write-Output (J $r4)

Write-Output '--- 5 整改（不满意那条）'
$r5 = POST '/admin/v2/qc/eqa/rectify' @{ id=$r2.data.id; rectifyAction='核查校准品批号，重新校准后复测满意；加强人员培训'; operator='admin' }
Write-Output (J $r5)
Write-Output '--- 6 重复整改'
$r6 = POST '/admin/v2/qc/eqa/rectify' @{ id=$r2.data.id; rectifyAction='再来一次' }
Write-Output (J $r6)

Write-Output '--- 7 eqa summary'
Write-Output (J (GET '/admin/v2/qc/eqa/summary'))
Write-Output '--- 8 eqa list'
$l = GET '/admin/v2/qc/eqa/list?page=1&size=10'
Write-Output ("total=$($l.data.total)")
$l.data.list | ForEach-Object { Write-Output ("  {0} | {1} | SDI {2} | 偏差 {3} | PT {4} | {5} | 整改 {6}" -f $_.itemName, $_.sampleNo, $_.sdi, $_.biasPct, $_.ptScore, $_.evaluation, $_.rectifyStatus) }

Write-Output '--- 9 缺陷（带体检号，回填姓名）'
$d1 = POST '/admin/v2/qc/defect/save' @{ peNo='TJ202612290010'; deptName='生化室'; defectType='ITEM'; defectLevel='MAJOR'; foundBy='admin'; remark='漏项：未做肝功能' }
Write-Output (J $d1)
Write-Output '--- 10 缺陷（科室级）'
$d2 = POST '/admin/v2/qc/defect/save' @{ deptName='放射科'; defectType='TAT'; defectLevel='MINOR'; foundBy='admin' }
Write-Output (J $d2)
Write-Output '--- 11 缺陷（既无体检号也无科室）'
Write-Output (J (POST '/admin/v2/qc/defect/save' @{ defectType='SIGN' }))
Write-Output '--- 12 缺陷（不存在的体检号）'
Write-Output (J (POST '/admin/v2/qc/defect/save' @{ peNo='NOPE123'; defectType='SIGN' }))

Write-Output '--- 13 缺陷整改'
Write-Output (J (POST '/admin/v2/qc/defect/handle' @{ id=$d1.data.id; action='补做肝功能并重出报告，已通知受检者'; handleBy='admin' }))
Write-Output '--- 14 重复整改'
Write-Output (J (POST '/admin/v2/qc/defect/handle' @{ id=$d1.data.id; action='再次' }))

Write-Output '--- 15 defect summary'
Write-Output (J (GET '/admin/v2/qc/defect/summary'))
Write-Output '--- 16 defect list'
$dl = GET '/admin/v2/qc/defect/list?page=1&size=10'
Write-Output ("total=$($dl.data.total)")
$dl.data.list | ForEach-Object { Write-Output ("  {0} {1} | {2} | {3} | {4}" -f $_.peNo, $_.personName, $_.deptName, $_.defectType, $_.status) }
Write-Output '--- 17 按状态过滤 OPEN'
$o = GET '/admin/v2/qc/defect/list?status=OPEN'
Write-Output ("open total=$($o.data.total)")
