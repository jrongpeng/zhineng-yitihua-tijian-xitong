$ErrorActionPreference = 'Stop'
$tk = Get-Content -LiteralPath 'D:\DownLoad\hms-parent\_run\tk.txt' -Raw
$h = @{ Authorization = "Bearer $tk" }
$base = 'http://127.0.0.1:8079/admin/v2/ai'

function PostJson($url, $obj) {
  $json = if ($null -eq $obj) { '{}' } else { $obj | ConvertTo-Json -Depth 8 -Compress }
  return Invoke-RestMethod -Uri $url -Method Post -Headers $h -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($json))
}

$sample = Invoke-RestMethod -Uri "$base/ocr/sample" -Headers $h
Write-Output ("SAMPLE_BYTES=" + $sample.data.text.Length)

$body = @{ peNo = 'TJ202612290010'; name = ''; sourceFile = '外院检验报告（样例）'; text = $sample.data.text }
$parsed = PostJson "$base/ocr/parse" $body
if ($parsed.code -ne '0') { Write-Output ("PARSE_FAIL=" + $parsed.message); exit 1 }
Write-Output ("PARSE taskNo=" + $parsed.data.taskNo + " items=" + $parsed.data.itemCnt + " abnormal=" + $parsed.data.abnormalCnt + " name=" + $parsed.data.name + " age=" + $parsed.data.age)
foreach ($it in $parsed.data.items) {
  Write-Output ("  " + $it.itemName + " | " + $it.resultVal + " | " + $it.unit + " | " + $it.refRange + " | " + $it.flag)
}
$taskId = $parsed.data.taskId

$pg = Invoke-RestMethod -Uri "$base/ocr/page?page=1&size=5" -Headers $h
Write-Output ("PAGE total=" + $pg.data.total + " rows=" + $pg.data.rows.Count)
$one = Invoke-RestMethod -Uri "$base/ocr/task/$taskId" -Headers $h
Write-Output ("TASK items=" + $one.data.items.Count + " status=" + $one.data.statusFlag)

$conf = PostJson "$base/ocr/task/$taskId/confirm" $null
Write-Output ("CONFIRM status=" + $conf.data.statusFlag + " itemCnt=" + $conf.data.itemCnt + " abnormal=" + $conf.data.abnormalCnt)

$hist = Invoke-RestMethod -Uri "$base/schedule/history" -Headers $h
Write-Output ("HIST days=" + $hist.data.totalDays + " avgDay=" + $hist.data.avgPerDay + " curveSource=" + $hist.data.curveSource + " curveN=" + $hist.data.curve.Count)
Write-Output ("HIST note=" + $hist.data.curveNote)

$gen = PostJson "$base/schedule/generate" @{ dateFrom = '2027-01-03'; dateTo = '2027-01-09'; factor = 1.10 }
Write-Output ("GEN planCnt=" + $gen.data.planCnt + " personTotal=" + $gen.data.personTotal + " curve=" + $gen.data.curveSource)
$gen.data.rows | Select-Object -First 6 | ForEach-Object { Write-Output ("  " + $_.planDate + " " + $_.weekdayName + " " + $_.timeSlot + " cap=" + $_.suggestCapacity + " hist=" + $_.histAvg + " st=" + $_.statusFlag) }
