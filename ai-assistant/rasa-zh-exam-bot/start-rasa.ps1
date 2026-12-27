# 启动 Rasa 中文 NLU 服务（端口 5005），供 hms-admin-api 的客服机器人做意图识别。
#
# 用法（任意位置执行）：
#   powershell -ExecutionPolicy Bypass -File .\start-rasa.ps1
# 或在本目录：
#   .\start-rasa.ps1
#
# 说明：
# - 先用脚本自带补丁修掉 Rasa 3.6 在 Windows 上解压模型失败的 bug（幂等，可重复跑）
# - 模型文件 models\exam-zh.tar.gz 必须先由 train-rasa.ps1 训练出来
# - 就绪约 45~60 秒（要加载 tensorflow），日志在 ..\rasa-run.log / rasa-run.err.log

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location -LiteralPath $root
$env:PYTHONIOENCODING = 'utf-8'
$env:PYTHONUTF8 = '1'

$py = Join-Path $root '.venv\Scripts\python.exe'
if (-not (Test-Path -LiteralPath $py)) {
    Write-Error "没找到 venv：$py（先按 README 用 uv 装 Rasa 3.6）"
    exit 1
}
$model = Join-Path $root 'models\exam-zh.tar.gz'
if (-not (Test-Path -LiteralPath $model)) {
    Write-Error "没找到模型：$model（先跑 train-rasa.ps1）"
    exit 1
}

# 1) 修 Windows 解压 bug（幂等）
& $py (Join-Path $root '..\..\scripts\patch-rasa-win.py')

# 2) 清掉旧进程占着 5005 的情况
Get-NetTCPConnection -LocalPort 5005 -State Listen -ErrorAction SilentlyContinue |
    ForEach-Object { Stop-Process -Id $_.OwningProcess -Force -ErrorAction SilentlyContinue }

# 3) 起服务
$log = Join-Path $root '..\..\..\rasa-run.log'
Start-Process -FilePath $py `
    -ArgumentList '-m', 'rasa', 'run', '--model', 'models\exam-zh.tar.gz', '--enable-api', '--cors', '*', '--port', '5005' `
    -WorkingDirectory $root -WindowStyle Hidden `
    -RedirectStandardOutput $log -RedirectStandardError ($log -replace '\.log$', '.err.log')

Write-Host 'Rasa 启动中，等端口 5005 就绪...'
$ok = $false
for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Seconds 2
    if ((Get-NetTCPConnection -LocalPort 5005 -State Listen -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0) {
        $ok = $true
        break
    }
}
if (-not $ok) { Write-Error "60 秒内端口没起来，看日志：$log"; exit 1 }

Start-Sleep -Seconds 8
$body = [System.Text.Encoding]::UTF8.GetBytes('{ "text": "我想给父母买个全面点的体检套餐" }')
try {
    $r = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:5005/model/parse' `
        -ContentType 'application/json; charset=utf-8' -Body $body -TimeoutSec 30
    Write-Host ("Rasa 就绪：5005 已监听，示例意图 {0} ({1:N2})" -f $r.intent.name, $r.intent.confidence)
} catch {
    Write-Error "服务起来了但 /model/parse 不通：$($_.Exception.Message)；看日志 $log"
    exit 1
}
