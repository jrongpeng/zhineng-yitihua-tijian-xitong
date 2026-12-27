# 训练 Rasa 中文 NLU 模型，产物 models\exam-zh.tar.gz（约 25MB，需 2~3 分钟）。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File .\train-rasa.ps1
#
# 改了 data\nlu.yml（话术/意图）、domain.yml（意图与槽位）、config.yml（pipeline）之后都要重训，
# 训完重启 rasa run（start-rasa.ps1）才生效。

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

& $py (Join-Path $root '..\..\scripts\patch-rasa-win.py') | Out-Null

Get-NetTCPConnection -LocalPort 5005 -State Listen -ErrorAction SilentlyContinue |
    ForEach-Object { Stop-Process -Id $_.OwningProcess -Force -ErrorAction SilentlyContinue }

$log = Join-Path $root '..\..\..\rasa-train.log'
$t0 = Get-Date
& $py -m rasa train --config config.yml --domain domain.yml --data data --out models --fixed-model-name exam-zh *> $log
if ($LASTEXITCODE -ne 0) {
    Write-Error "训练失败，看日志 $log"
    Get-Content -LiteralPath $log -Tail 30
    exit 1
}
$m = Get-Item -LiteralPath (Join-Path $root 'models\exam-zh.tar.gz')
Write-Host ("训练完成，用时 {0:N0} 秒，模型 {1:N1}MB → {2}" -f ((Get-Date) - $t0).TotalSeconds, ($m.Length / 1MB), $m.FullName)
Write-Host '接着跑 start-rasa.ps1 起服务，或重启已有的 rasa run。'
