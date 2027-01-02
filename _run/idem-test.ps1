$ErrorActionPreference = 'Stop'
$base = 'http://127.0.0.1:8079'

function PostJson([string]$url, $obj, [string]$token) {
    $json = if ($obj -eq $null) { '{}' } else { $obj | ConvertTo-Json -Depth 8 -Compress }
    $bytes = [Text.Encoding]::UTF8.GetBytes($json)
    $h = @{}
    if ($token) { $h['Authorization'] = "Bearer $token" }
    return Invoke-RestMethod -Uri $url -Method Post -Headers $h -Body $bytes -ContentType 'application/json; charset=utf-8' -SkipHttpErrorCheck
}

function GetJson([string]$url, [string]$token) {
    $h = @{}
    if ($token) { $h['Authorization'] = "Bearer $token" }
    return Invoke-RestMethod -Uri $url -Method Get -Headers $h -SkipHttpErrorCheck
}

# 1) 登录
$login = PostJson "$base/admin/auth/login" @{ username = 'admin'; password = '123456' } $null
$tk = $login.data.accessToken
Write-Output "LOGIN code=$($login.code) tokenLen=$($tk.Length)"

$no = 'TJ202612220009'
$no2 = 'TJ202612220007'

# 2) 退费申请 + 审批
$ap1 = PostJson "$base/admin/v2/cashier/refund/apply" @{ no = $no; amount = 1; refundType = 'PART'; reason = '幂等自测' } $tk
Write-Output "APPLY => code=$($ap1.code) id=$($ap1.data.id) amount=$($ap1.data.amount)"
$rid1 = $ap1.data.id
$appr = PostJson "$base/admin/v2/cashier/refund/approve" @{ id = $rid1; pass = $true; operator = '自测审批' } $tk
Write-Output "APPROVE => code=$($appr.code) data=$($appr.data)"

# 3) 顺序重复执行 3 次（模拟双击）
for ($i = 1; $i -le 3; $i++) {
    $ex = PostJson "$base/admin/v2/cashier/refund/execute" @{ id = $rid1; operator = '自测收费' } $tk
    Write-Output "EXEC#seq$i => code=$($ex.code) msg=$($ex.message) totalPaid=$($ex.data.totalPaid)"
}

# 4) 真并发：新造一张退费单，审批后 4 个请求同时执行
$ap2 = PostJson "$base/admin/v2/cashier/refund/apply" @{ no = $no; amount = 1; refundType = 'PART'; reason = '并发自测' } $tk
$rid2 = $ap2.data.id
Write-Output "APPLY2 => code=$($ap2.code) id=$rid2 amount=$($ap2.data.amount)"
$appr2 = PostJson "$base/admin/v2/cashier/refund/approve" @{ id = $rid2; pass = $true; operator = '自测审批' } $tk
Write-Output "APPROVE2 => code=$($appr2.code)"

$results = 1..4 | ForEach-Object -Parallel {
    $u = $using:base + '/admin/v2/cashier/refund/execute'
    $b = [Text.Encoding]::UTF8.GetBytes("{`"id`":$($using:rid2),`"operator`":`"并发自测`"}")
    $h = @{ Authorization = "Bearer $($using:tk)" }
    $r = Invoke-RestMethod -Uri $u -Method Post -Headers $h -Body $b -ContentType 'application/json; charset=utf-8' -SkipHttpErrorCheck
    [pscustomobject]@{ code = $r.code; msg = $r.message }
} -ThrottleLimit 4
$ok = ($results | Where-Object { $_.code -eq '0' }).Count
$conflict = ($results | Where-Object { $_.code -eq '40900' }).Count
Write-Output "CONCURRENT => total=4 ok=$ok conflict40900=$conflict"
$results | ForEach-Object { Write-Output ("  - " + $_.code + " " + $_.msg) }

# 5) 报告发放重复提交（同一体检号连发两次）
$g1 = PostJson "$base/admin/v2/report1/grant" @{ nos = @($no2); operator = '自测发放' } $tk
if ($g1.code -eq '0') {
    Write-Output "GRANT#1 => ok=$($g1.data.ok) detail=$((@($g1.data.results) | Select-Object -First 1).message)"
} else {
    Write-Output "GRANT#1 => code=$($g1.code) msg=$($g1.message)"
}
$g2 = PostJson "$base/admin/v2/report1/grant" @{ nos = @($no2); operator = '自测发放' } $tk
if ($g2.code -eq '0') {
    Write-Output "GRANT#2 => ok=$($g2.data.ok) detail=$((@($g2.data.results) | Select-Object -First 1).message)"
} else {
    Write-Output "GRANT#2 => code=$($g2.code) msg=$($g2.message)"
}

Write-Output "RID1=$rid1 RID2=$rid2 NO2=$no2"


