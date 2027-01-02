$ErrorActionPreference = 'Stop'
$mysql = 'D:\Program\mysql8\bin\mysql.exe'
$runDir = 'D:\DownLoad\hms-parent\_run'
$CAMPUS_MAIN = '1000000000000000002'
$CAMPUS_OTHER = '1000000000000000077'
$USER = '1000000000000000100'

function Sql([string]$text) {
    $f = Join-Path $runDir ('_s_' + [guid]::NewGuid().ToString('N').Substring(0,8) + '.sql')
    Set-Content -LiteralPath $f -Value $text -Encoding UTF8
    $out = Join-Path $runDir ('_s_' + [guid]::NewGuid().ToString('N').Substring(0,8) + '.txt')
    Start-Process -FilePath $mysql -ArgumentList '--host=127.0.0.1','--user=hms','--password=Hms@123456','--database=hms','--default-character-set=utf8mb4' -RedirectStandardInput $f -RedirectStandardOutput $out -Wait -NoNewWindow
    $r = Get-Content -LiteralPath $out -Raw
    Remove-Item -LiteralPath $f,$out -Force
    return $r
}

# 1) 造测试数据
Sql @"
DELETE FROM pe_critical_value WHERE critical_no LIKE 'CVTEST%';
DELETE FROM pe_positive_notice WHERE notice_no LIKE 'PNTEST%';
INSERT INTO pe_critical_value (critical_no,visit_no,person_name,item_name,result_value,critical_level,found_at,deadline_at,status,institution_id,campus_id)
VALUES ('CVTEST-A','TJTEST001','自测甲','血糖','22.1','A',NOW(),DATE_ADD(NOW(),INTERVAL 30 MINUTE),'WAIT_NOTIFY',1,$CAMPUS_MAIN),
       ('CVTEST-B','TJTEST002','自测乙','血钾','7.3','A',NOW(),DATE_ADD(NOW(),INTERVAL 30 MINUTE),'WAIT_NOTIFY',1,$CAMPUS_OTHER);
INSERT INTO pe_positive_notice (notice_id,notice_no,visit_no,person_name,level,msg_type,msg_content,item_name,result_value,institution_id,campus_id)
VALUES (9000000000000000001,'PNTEST-A','TJTEST001','自测甲','B','POSITIVE','自测阳性A','血糖','22.1',1,$CAMPUS_MAIN),
       (9000000000000000002,'PNTEST-B','TJTEST002','自测乙','B','POSITIVE','自测阳性B','血钾','7.3',1,$CAMPUS_OTHER);
"@ | Out-Null

$login = Invoke-RestMethod -Uri 'http://127.0.0.1:8079/admin/auth/login' -Method Post -Body ([Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}')) -ContentType 'application/json; charset=utf-8'
$tok = $login.data.accessToken
$H = @{ Authorization = "Bearer $tok" }

function GetCount([string]$url) {
    $r = Invoke-RestMethod -Uri $url -Headers $H -Method Get
    return $r.data
}

$log = @()
function Add-Log([string]$k, $v) { $script:log += "$k => $v"; Write-Output "$k => $v" }

# 2) 全院（默认 scope_type=1）
$eff = GetCount 'http://127.0.0.1:8079/admin/v2/data-scope/effective'
Add-Log 'effective(all)' ($eff | ConvertTo-Json -Compress)
$cv = GetCount 'http://127.0.0.1:8079/admin/v2/critical/list?keyword=TJTEST&pageSize=50'
$pn = GetCount 'http://127.0.0.1:8079/admin/v2/positive-notice/list?keyword=TJTEST&pageSize=50'
Add-Log 'all cv.total' $cv.total
Add-Log 'all pn.total' $pn.total

# 3) 指定总院院区
Sql "UPDATE sys_user_data_scope SET scope_type=2, scope_ids='$CAMPUS_MAIN' WHERE user_id='$USER';" | Out-Null
$eff2 = GetCount 'http://127.0.0.1:8079/admin/v2/data-scope/effective'
Add-Log 'effective(campus2)' ($eff2 | ConvertTo-Json -Compress)
$cv2 = GetCount ('http://127.0.0.1:8079/admin/v2/critical/list?keyword=TJTEST&pageSize=50')
$pn2 = GetCount 'http://127.0.0.1:8079/admin/v2/positive-notice/list?keyword=TJTEST&pageSize=50'
Add-Log 'campus2 cv.total' $cv2.total
Add-Log 'campus2 pn.total' $pn2.total

# 4) 不可查看
Sql "UPDATE sys_user_data_scope SET scope_type=3, scope_ids='13' WHERE user_id='$USER';" | Out-Null
Sql "UPDATE sys_user_data_scope SET data_level=3, scope_type=1, scope_ids=NULL WHERE user_id='$USER';" | Out-Null
$eff3 = GetCount 'http://127.0.0.1:8079/admin/v2/data-scope/effective'
Add-Log 'effective(denied)' ($eff3 | ConvertTo-Json -Compress)
$cv3 = GetCount 'http://127.0.0.1:8079/admin/v2/critical/list?keyword=TJTEST&pageSize=50'
$pn3 = GetCount 'http://127.0.0.1:8079/admin/v2/positive-notice/list?keyword=TJTEST&pageSize=50'
Add-Log 'denied cv.total' $cv3.total
Add-Log 'denied pn.total' $pn3.total
Add-Log 'denied cv.scope' ($cv3.dataScope | ConvertTo-Json -Compress)
Add-Log 'denied pn.scope' ($pn3.dataScope | ConvertTo-Json -Compress)

# 5) 还原 + 清数据
Sql "UPDATE sys_user_data_scope SET data_level=1, scope_type=1, scope_ids=NULL WHERE user_id='$USER';
DELETE FROM pe_critical_value WHERE critical_no LIKE 'CVTEST%';
DELETE FROM pe_positive_notice WHERE notice_no LIKE 'PNTEST%';" | Out-Null

$cv4 = GetCount 'http://127.0.0.1:8079/admin/v2/critical/list?keyword=TJTEST&pageSize=50'
Add-Log 'restored cv.total' $cv4.total
Add-Log 'restored cv.scope' ($cv4.dataScope | ConvertTo-Json -Compress)

Set-Content -LiteralPath (Join-Path $runDir 'scope-test.log') -Value ($log -join "`r`n") -Encoding UTF8


