$ErrorActionPreference = 'Stop'
$mysql = 'D:\Program\mysql8\bin\mysql.exe'
$runDir = 'D:\DownLoad\hms-parent\_run'
$CAMPUS_MAIN = '1000000000000000002'
$CAMPUS_OTHER = '1000000000000000077'
$USER = '1000000000000000100'

function Sql([string]$text) {
    $f = Join-Path $runDir ('_s2_' + [guid]::NewGuid().ToString('N').Substring(0,8) + '.sql')
    Set-Content -LiteralPath $f -Value $text -Encoding UTF8
    $out = Join-Path $runDir ('_s2_' + [guid]::NewGuid().ToString('N').Substring(0,8) + '.txt')
    Start-Process -FilePath $mysql -ArgumentList '--host=127.0.0.1','--user=hms','--password=Hms@123456','--database=hms','--default-character-set=utf8mb4' -RedirectStandardInput $f -RedirectStandardOutput $out -Wait -NoNewWindow
    $r = Get-Content -LiteralPath $out -Raw
    Remove-Item -LiteralPath $f,$out -Force
    return $r
}

Sql @"
DELETE FROM pe_critical_value WHERE critical_no LIKE 'CVT2%';
DELETE FROM pe_positive_notice WHERE notice_no LIKE 'PNT2%';
INSERT INTO pe_critical_value (critical_no,visit_no,person_name,item_name,result_value,critical_level,found_at,deadline_at,status,institution_id,campus_id)
VALUES ('CVT2-A','TJTEST101','自测甲','血糖','22.1','A',NOW(),DATE_ADD(NOW(),INTERVAL 30 MINUTE),'WAIT_NOTIFY',1,$CAMPUS_MAIN),
       ('CVT2-B','TJTEST102','自测乙','血钾','7.3','A',NOW(),DATE_ADD(NOW(),INTERVAL 30 MINUTE),'WAIT_NOTIFY',1,$CAMPUS_OTHER);
INSERT INTO pe_positive_notice (notice_id,notice_no,visit_no,person_name,level,msg_type,msg_content,item_name,result_value,institution_id,campus_id)
VALUES (9100000000000000001,'PNT2-A','TJTEST101','自测甲','B','POSITIVE','自测阳性A','血糖','22.1',1,$CAMPUS_MAIN),
       (9100000000000000002,'PNT2-B','TJTEST102','自测乙','B','POSITIVE','自测阳性B','血钾','7.3',1,$CAMPUS_OTHER);
"@ | Out-Null

$idA = ((Sql "SELECT id FROM pe_critical_value WHERE critical_no='CVT2-A' LIMIT 1;").Trim() -split "`r?`n" | Where-Object { $_ -match '^\d+$' } | Select-Object -First 1)
$idB = ((Sql "SELECT id FROM pe_critical_value WHERE critical_no='CVT2-B' LIMIT 1;").Trim() -split "`r?`n" | Where-Object { $_ -match '^\d+$' } | Select-Object -First 1)
$nA = ((Sql "SELECT notice_id FROM pe_positive_notice WHERE notice_no='PNT2-A' LIMIT 1;").Trim() -split "`r?`n" | Where-Object { $_ -match '^\d+$' } | Select-Object -First 1)
$nB = ((Sql "SELECT notice_id FROM pe_positive_notice WHERE notice_no='PNT2-B' LIMIT 1;").Trim() -split "`r?`n" | Where-Object { $_ -match '^\d+$' } | Select-Object -First 1)

$login = Invoke-RestMethod -Uri 'http://127.0.0.1:8079/admin/auth/login' -Method Post -Body ([Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}')) -ContentType 'application/json; charset=utf-8'
$tok = $login.data.accessToken
$H = @{ Authorization = "Bearer $tok" }

$log = @()
function Add-Log([string]$k, $v) { $script:log += "$k => $v"; Write-Output "$k => $v" }
function GetData([string]$url) { (Invoke-RestMethod -Uri $url -Headers $H -Method Get).data }

# 1) 全院
$s1 = GetData 'http://127.0.0.1:8079/admin/v2/critical/summary'
$p1 = GetData 'http://127.0.0.1:8079/admin/v2/positive-notice/pending?limit=20'
$d1 = GetData "http://127.0.0.1:8079/admin/v2/critical/detail?id=$idB"
Add-Log 'all cv.total' $s1.total
Add-Log 'all pn.unread' $p1.unreadCount
Add-Log 'all detail(B) code' ($(if ($d1) { 'ok' } else { 'null' }))

# 2) 指定主院区
Sql "UPDATE sys_user_data_scope SET data_level=1, scope_type=2, scope_ids='$CAMPUS_MAIN' WHERE user_id='$USER';" | Out-Null
$s2 = GetData 'http://127.0.0.1:8079/admin/v2/critical/summary'
$p2 = GetData 'http://127.0.0.1:8079/admin/v2/positive-notice/pending?limit=20'
Add-Log 'campus cv.total' $s2.total
Add-Log 'campus pn.unread' $p2.unreadCount
$dA = Invoke-RestMethod -Uri "http://127.0.0.1:8079/admin/v2/critical/detail?id=$idA" -Headers $H
Add-Log 'campus detail(A)' "code=$($dA.code)"
$dB = Invoke-RestMethod -Uri "http://127.0.0.1:8079/admin/v2/critical/detail?id=$idB" -Headers $H
Add-Log 'campus detail(B)' "code=$($dB.code) msg=$($dB.message)$($dB.msg)"
$pA = Invoke-RestMethod -Uri "http://127.0.0.1:8079/admin/v2/positive-notice/detail?id=$nA" -Headers $H
$pB = Invoke-RestMethod -Uri "http://127.0.0.1:8079/admin/v2/positive-notice/detail?id=$nB" -Headers $H
Add-Log 'campus pn detail(A/B)' "code=$($pA.code)/$($pB.code)"

# 3) 不可查看
Sql "UPDATE sys_user_data_scope SET data_level=3, scope_type=1, scope_ids=NULL WHERE user_id='$USER';" | Out-Null
$s3 = GetData 'http://127.0.0.1:8079/admin/v2/critical/summary'
$p3 = GetData 'http://127.0.0.1:8079/admin/v2/positive-notice/pending?limit=20'
Add-Log 'denied cv.total' $s3.total
Add-Log 'denied cv.waitNotify' $s3.waitNotify
Add-Log 'denied pn.unread' $p3.unreadCount
$d3 = Invoke-RestMethod -Uri "http://127.0.0.1:8079/admin/v2/critical/detail?id=$idA" -Headers $H
Add-Log 'denied detail(A)' "code=$($d3.code)"

# 4) 还原 + 清数据
Sql "UPDATE sys_user_data_scope SET data_level=1, scope_type=1, scope_ids=NULL WHERE user_id='$USER';
DELETE FROM pe_critical_value WHERE critical_no LIKE 'CVT2%';
DELETE FROM pe_positive_notice WHERE notice_no LIKE 'PNT2%';" | Out-Null
$s4 = GetData 'http://127.0.0.1:8079/admin/v2/critical/summary'
Add-Log 'restored cv.total' $s4.total

Set-Content -LiteralPath (Join-Path $runDir 'scope-test2.log') -Value ($log -join "`r`n") -Encoding UTF8
