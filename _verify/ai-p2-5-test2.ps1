$ErrorActionPreference = 'Stop'
$tk = Get-Content -LiteralPath 'D:\DownLoad\hms-parent\_run\tk.txt' -Raw
$h = @{ Authorization = "Bearer $tk" }
$base = 'http://127.0.0.1:8079/admin/v2/ai'

function PostJson($url, $obj) {
  $json = if ($null -eq $obj) { '{}' } else { $obj | ConvertTo-Json -Depth 8 -Compress }
  return Invoke-RestMethod -Uri $url -Method Post -Headers $h -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($json))
}

$pgRaw = (Invoke-WebRequest -Uri "$base/ocr/page?page=1&size=5" -Headers $h).Content
Write-Output ("OCR_PAGE=" + $pgRaw.Substring(0, [Math]::Min(420, $pgRaw.Length)))

$gen = PostJson "$base/schedule/generate" @{ dateFrom = '2027-01-03'; dateTo = '2027-01-09'; factor = 1.10 }
Write-Output ("GEN planCnt=" + $gen.data.planCnt + " personTotal=" + $gen.data.personTotal)
$gen.data.rows | Select-Object -First 3 | ForEach-Object { Write-Output ("  " + $_.planDate + " " + $_.timeSlot + " cap=" + $_.suggestCapacity + " | " + $_.basis) }

$app = PostJson "$base/schedule/apply" @{ dateFrom = '2027-01-03'; dateTo = '2027-01-09' }
Write-Output ("APPLY inserted=" + $app.data.inserted + " updated=" + $app.data.updated + " applied=" + $app.data.applied)
$plan = Invoke-RestMethod -Uri "$base/schedule/plan?dateFrom=2027-01-03&dateTo=2027-01-05" -Headers $h
Write-Output ("PLAN_RETURN=" + ($plan.data | ConvertTo-Json -Depth 3 -Compress).Substring(0, 300))
