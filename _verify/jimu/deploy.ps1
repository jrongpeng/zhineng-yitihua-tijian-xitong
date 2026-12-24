# 读 reports.json，把五套积木报表模板（JSON）与数据集部署到库中，便于先迭代版式。
$ErrorActionPreference = 'Stop'
$dir = 'D:\DownLoad\hms-parent\hms-admin-api\src\main\resources\jmreport\guide'
$cfg = Get-Content -Raw -Encoding UTF8 'D:\DownLoad\hms-parent\_verify\jimu\reports.json' | ConvertFrom-Json
$sqlPath = 'D:\DownLoad\hms-parent\_verify\jimu\deploy.sql'

# 数据库口令从环境变量读取，不在脚本里硬编码（仓库公开）
$dbPwd = $env:HMS_DB_PASSWORD
if ([string]::IsNullOrWhiteSpace($dbPwd)) { throw '请先设置环境变量 HMS_DB_PASSWORD（hms 库口令）后再运行本脚本' }

function ShortId([string]$seed) {
    $sha = [System.Security.Cryptography.SHA1]::Create()
    $bytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($seed))
    return 'hgs' + ([System.BitConverter]::ToString($bytes) -replace '-', '').Substring(0, 20).ToLower()
}
$sb = New-Object System.Text.StringBuilder
[void]$sb.AppendLine('SET NAMES utf8mb4;')
foreach ($rep in $cfg.reports) {
    $json = (Get-Content -Raw -Encoding UTF8 (Join-Path $dir $rep.file)).Replace("`r", ' ').Replace("`n", ' ').Replace("'", "''")
    $id = $rep.id
    [void]$sb.Append("INSERT INTO jimu_report (id, code, name, note, status, type, json_str, create_by, create_time, update_by, update_time, del_flag, api_method, api_code, template) ")
    [void]$sb.Append("VALUES ('$id','$($rep.code)','$($rep.name)','按体检号加载人员与项目明细，供导检单套打使用','1','0','")
    [void]$sb.Append($json)
    [void]$sb.AppendLine("','admin',NOW(),'admin',NOW(),0,'','',0) ON DUPLICATE KEY UPDATE name=VALUES(name), json_str=VALUES(json_str), update_time=NOW();")

    foreach ($ds in $rep.datasets) {
        $dsId = ShortId ("db|" + $id + "|" + $ds.key)
        [void]$sb.Append("INSERT INTO jimu_report_db (id, jimu_report_id, create_by, update_by, create_time, update_time, db_code, db_ch_name, db_type, db_table_name, db_dyn_sql, db_key, tb_db_key, tb_db_table_name, java_type, java_value, api_url, api_method, is_list, is_page, db_source, db_source_type, json_data, iz_shared_source) ")
        [void]$sb.Append("VALUES ('$dsId','$id','admin','admin',NOW(),NOW(),'$($ds.key)','$($ds.cn)','2','','','$($ds.key)','','','spring-key','$($ds.bean)','','0','$($ds.list)','0','','','',0) ")
        [void]$sb.AppendLine("ON DUPLICATE KEY UPDATE db_ch_name=VALUES(db_ch_name), java_type='spring-key', java_value=VALUES(java_value), is_list=VALUES(is_list);")

        $paramId = ShortId ("pm|" + $id + "|" + $ds.key)
        [void]$sb.Append("INSERT INTO jimu_report_db_param (id, jimu_report_head_id, create_by, update_by, create_time, update_time, param_name, param_txt, param_value, order_num, search_flag, widget_type, search_mode, dict_code, search_format) ")
        [void]$sb.AppendLine("VALUES ('$paramId','$dsId','admin','admin',NOW(),NOW(),'visitNo','体检号','TJ202612210001',1,1,'String',1,'','') ON DUPLICATE KEY UPDATE param_txt=VALUES(param_txt), search_flag=1;")
    }
}
$sb.ToString() | Out-File -Encoding utf8 -NoNewline $sqlPath
"sql bytes=" + (Get-Item $sqlPath).Length
Get-Content -Raw $sqlPath | & 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --password=$dbPwd --database=hms --default-character-set=utf8mb4 2>&1 | Out-String
& 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --password=$dbPwd --database=hms -e "SELECT id,code,LENGTH(json_str) len FROM jimu_report WHERE code LIKE 'HMS_GUIDE_SLIP%'; SELECT jimu_report_id, db_code, java_value, is_list FROM jimu_report_db WHERE jimu_report_id LIKE 'hms-guide-slip%' ORDER BY jimu_report_id, db_code;" 2>&1 | Out-String