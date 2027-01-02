$ErrorActionPreference = 'Stop'
$base = 'http://127.0.0.1:8079'

function PostJson([string]$url, $obj, [string]$token) {
    $json = if ($obj -eq $null) { '{}' } else { $obj | ConvertTo-Json -Depth 8 -Compress }
    $bytes = [Text.Encoding]::UTF8.GetBytes($json)
    $h = @{}
    if ($token) { $h['Authorization'] = "Bearer $token" }
    return Invoke-RestMethod -Uri $url -Method Post -Headers $h -Body $bytes -ContentType 'application/json; charset=utf-8' -SkipHttpErrorCheck
}

$login = PostJson "$base/admin/auth/login" @{ username = 'admin'; password = '123456' } $null
$tk = $login.data.accessToken
$no = 'TJ202612220009'

$results = 1..4 | ForEach-Object -Parallel {
    $u = $using:base + '/admin/v2/cashier/pay'
    $b = [Text.Encoding]::UTF8.GetBytes("{`"no`":`"$($using:no)`",`"payments`":[{`"channel`":`"现金`",`"amount`":1}],`"operator`":`"并发自测`"}")
    $h = @{ Authorization = "Bearer $($using:tk)" }
    $r = Invoke-RestMethod -Uri $u -Method Post -Headers $h -Body $b -ContentType 'application/json; charset=utf-8' -SkipHttpErrorCheck
    [pscustomobject]@{ code = $r.code; msg = $r.message }
} -ThrottleLimit 4

$ok = ($results | Where-Object { $_.code -eq '0' }).Count
Write-Output "PAY CONCURRENT => total=4 ok=$ok"
$results | ForEach-Object { Write-Output ("  - " + $_.code + " " + $_.msg) }
