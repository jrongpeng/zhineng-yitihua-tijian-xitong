$ErrorActionPreference = 'Stop'
$mysql = 'D:\Program\mysql8\bin\mysql.exe'
$runDir = 'D:\DownLoad\hms-parent\_run'
$CAMPUS_MAIN = '1000000000000000002'
$CAMPUS_OTHER = '1000000000000000077'
$USER = '1000000000000000100'

function Sql([string]$text) {
    $f = Join-Path $runDir ('_r_' + [guid]::NewGuid().ToString('N').Substring(0,8) + '.sql')
    Set-Content -LiteralPath $f -Value $text -Encoding UTF8
    $out = Join-Path $runDir ('_r_' + [guid]::NewGuid().ToString('N').Substring(0,8) + '.txt')
    Start-Process -FilePath $mysql -ArgumentList '--host=127.0.0.1','--user=hms','--password=Hms@123456','--database=hms','--default-character-set=utf8mb4' -RedirectStandardInput $f -RedirectStandardOutput $out -Wait -NoNewWindow
    $r = Get-Content -LiteralPath $out -Raw
    Remove-Item -LiteralPath $f,$out -Force
    return $r
}

Sql "DELETE FROM pe_reexam_apply WHERE apply_no LIKE 'RETEST%';
INSERT INTO pe_reexam_apply (id,apply_no,visit_no,person_name,campus_id,institution_id)
VALUES (9100000000000000001,'RETEST-A','TJTEST001','自测甲',$CAMPUS_MAIN,1),
       (9100000000000000002,'RETEST-B','TJTEST002','自测乙',$CAMPUS_OTHER,1);" | Out-Null

$login = Invoke-RestMethod -Uri 'http://127.0.0.1:8079/admin/auth/login' -Method Post -Body ([Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}')) -ContentType 'application/json; charset=utf-8'
$H = @{ Authorization = "Bearer $($login.data.accessToken)" }
function FlowTotal {
    $r = Invoke-RestMethod -Uri 'http://127.0.0.1:8079/admin/v2/reexam/flow/list' -Method Post -Headers $H -Body ([Text.Encoding]::UTF8.GetBytes('{"page":1,"size":10,"visitNo":"TJTEST"}')) -ContentType 'application/json; charset=utf-8'
    return $r.data
}

$l = @()
$d1 = FlowTotal; $l += "all total=$($d1.total) rows=$($d1.rows.Count) scope=$($d1.dataScope | ConvertTo-Json -Compress)"

Sql "UPDATE sys_user_data_scope SET scope_type=2, scope_ids='$CAMPUS_MAIN' WHERE user_id='$USER';" | Out-Null
$d2 = FlowTotal; $l += "campus2 total=$($d2.total) rows=$($d2.rows.Count) scope=$($d2.dataScope | ConvertTo-Json -Compress)"

Sql "UPDATE sys_user_data_scope SET data_level=3, scope_type=1, scope_ids=NULL WHERE user_id='$USER';" | Out-Null
$d3 = FlowTotal; $l += "denied total=$($d3.total) denied=$($d3.dataScope.denied)"

Sql "UPDATE sys_user_data_scope SET data_level=1, scope_type=1, scope_ids=NULL WHERE user_id='$USER';
DELETE FROM pe_reexam_apply WHERE apply_no LIKE 'RETEST%';" | Out-Null
$d4 = FlowTotal; $l += "restored total=$($d4.total)"
$l | ForEach-Object { Write-Output $_ }
Set-Content -LiteralPath (Join-Path $runDir 'reexam-scope-test.log') -Value ($l -join "`r`n") -Encoding UTF8

