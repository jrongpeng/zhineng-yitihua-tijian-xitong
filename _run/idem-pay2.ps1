$ErrorActionPreference = 'Stop'
$base = 'http://127.0.0.1:8079'
$no = 'TJ202612280005'   # order 4000000000000003201，原始应收 520 已收 20；测试前临时把应收改为 21 制造 remain=1

function PostJson([string]$url, $obj, [string]$token) {
    $json = if ($obj -eq $null) { '{}' } else { $obj | ConvertTo-Json -Depth 8 -Compress }
    $bytes = [Text.Encoding]::UTF8.GetBytes($json)
    $h = @{}
    if ($token) { $h['Authorization'] = "Bearer $token" }
    return Invoke-RestMethod -Uri $url -Method Post -Headers $h -Body $bytes -ContentType 'application/json; charset=utf-8' -SkipHttpErrorCheck
}

# 1) 临时改应收为 21.00（remain = 21 - 20 = 1）
$sql = "UPDATE pe_exam_order SET total_receivable = 21.00 WHERE order_id = 4000000000000003201; SELECT total_receivable, total_paid FROM pe_exam_order WHERE order_id=4000000000000003201;"
[IO.File]::WriteAllText('D:\DownLoad\hms-parent\_run\_setup-remain.sql', $sql, (New-Object System.Text.UTF8Encoding($false)))
Start-Process -FilePath 'D:\Program\mysql8\bin\mysql.exe' -ArgumentList '--host=127.0.0.1','--user=hms','--password=Hms@123456','--database=hms','--default-character-set=utf8mb4','--table' -RedirectStandardInput 'D:\DownLoad\hms-parent\_run\_setup-remain.sql' -RedirectStandardOutput 'D:\DownLoad\hms-parent\_run\_setup-remain.txt' -RedirectStandardError 'D:\DownLoad\hms-parent\_run\_setup-remain.err' -Wait
Write-Output (Get-Content -LiteralPath 'D:\DownLoad\hms-parent\_run\_setup-remain.txt' -Raw)

$login = PostJson "$base/admin/auth/login" @{ username = 'admin'; password = '123456' } $null
$tk = $login.data.accessToken

# 2) 4 个请求同时各收 1 元
$results = 1..4 | ForEach-Object -Parallel {
    $u = $using:base + '/admin/v2/cashier/pay'
    $b = [Text.Encoding]::UTF8.GetBytes("{`"no`":`"$($using:no)`",`"payments`":[{`"channel`":`"现金`",`"amount`":1}],`"operator`":`"并发自测2`"}")
    $h = @{ Authorization = "Bearer $($using:tk)" }
    $r = Invoke-RestMethod -Uri $u -Method Post -Headers $h -Body $b -ContentType 'application/json; charset=utf-8' -SkipHttpErrorCheck
    [pscustomobject]@{ code = $r.code; msg = $r.message; totalPaid = $r.data.totalPaid }
} -ThrottleLimit 4

$ok = ($results | Where-Object { $_.code -eq '0' }).Count
Write-Output "PAY CONCURRENT(remain=1) => total=4 ok=$ok"
$results | ForEach-Object { Write-Output ("  - " + $_.code + " " + $_.msg + " totalPaid=" + $_.totalPaid) }
