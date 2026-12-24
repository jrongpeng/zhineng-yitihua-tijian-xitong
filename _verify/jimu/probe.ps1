# 探针报表：验证积木报表的合并单元格语义、空单元格边框、列宽生效情况
$ErrorActionPreference = 'Stop'
$outDir = 'D:\DownLoad\hms-parent\_verify\jimu\probe'
if (-not (Test-Path $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }
$letters = 'ABCDEFGH'

function StyleSimple([string]$align, [int]$size, [bool]$bold, [string]$bg, [bool]$border) {
    $s = [ordered]@{ align = $align; valign = 'middle'; font = [ordered]@{ size = $size; color = '#000000' } }
    if ($bold) { $s.font['bold'] = $true }
    if ($bg) { $s['bgcolor'] = $bg }
    if ($border) {
        $s['border'] = [ordered]@{ top = @('thin', '#999'); right = @('thin', '#999'); bottom = @('thin', '#999'); left = @('thin', '#999') }
    }
    return $s
}

$styles = @(
    (StyleSimple 'left' 10 $false '' $true),
    (StyleSimple 'center' 10 $true '#58B2DC' $true),
    (StyleSimple 'center' 10 $false '#FFF8E1' $true)
)

$rowSpecs = @(
    @{ h = 30; cells = @(@{ col = 0; text = 'A1:H1 合并八列'; style = 1; merge = @(0, 7) }) },
    @{ h = 28; cells = @(@{ col = 0; text = 'A2:E2 合并五列'; style = 2; merge = @(0, 4) }, @{ col = 5; text = 'F2:H2 合并三列'; style = 1; merge = @(5, 7) }) },
    @{ h = 26; cells = @(
            @{ col = 0; text = 'c0'; style = 0; merge = $null },
            @{ col = 1; text = 'c1'; style = 0; merge = $null },
            @{ col = 2; text = 'c2'; style = 0; merge = $null },
            @{ col = 3; text = 'c3'; style = 0; merge = $null },
            @{ col = 4; text = 'c4'; style = 0; merge = $null },
            @{ col = 5; text = 'c5'; style = 0; merge = $null },
            @{ col = 6; text = 'c6'; style = 0; merge = $null },
            @{ col = 7; text = 'c7'; style = 0; merge = $null }) },
    @{ h = 26; cells = @(@{ col = 0; text = '只有 c0 和 c7'; style = 0; merge = $null }, @{ col = 7; text = 'c7'; style = 0; merge = $null }) }
)

$colWidths = @(46, 88, 88, 88, 70, 70, 64, 186)

$json = [ordered]@{}
$json['loopBlockList'] = @()
$json['querySetting'] = [ordered]@{ izOpenQueryBar = $false; izDefaultQuery = $true }
$json['queryFormSetting'] = [ordered]@{ useQueryForm = $false; dbKey = 'guideMain'; idField = 'visit_no' }
$json['dbexps'] = @()
$json['dicts'] = @()
$json['fillFormToolbar'] = [ordered]@{ show = $false; btnList = @() }
$json['freeze'] = 'A1'
$json['hidden'] = [ordered]@{ rows = @(); cols = @(); conditions = [ordered]@{ rows = [ordered]@{}; cols = [ordered]@{} } }
$json['autofilter'] = [ordered]@{}
$json['validations'] = @()
$json['zonedEditionList'] = @()
$json['submitHandlers'] = @()
$json['hiddenCells'] = @()
$json['displayConfig'] = [ordered]@{}
$json['fixedPrintHeadRows'] = @()
$json['fixedPrintTailRows'] = @()
$json['rpbar'] = [ordered]@{ show = $false; pageSize = ''; btnList = @() }
$json['fillFormInfo'] = [ordered]@{ layout = [ordered]@{ direction = 'horizontal'; width = 200; height = 45 } }
$json['fillFormStyle'] = 'default'
$json['freezeLineColor'] = 'rgb(185, 185, 185)'
$json['viewFitWidthRatio'] = 100
$json['isViewFitWidth'] = $false
$json['isViewContentHorizontalCenter'] = $false

$totalWidth = 0
$cols = [ordered]@{}
for ($c = 0; $c -lt $colWidths.Count; $c++) { $cols.Add("$c", [ordered]@{ width = $colWidths[$c] }); $totalWidth += $colWidths[$c] }
$cols.Add('len', $colWidths.Count)
$json['cols'] = $cols
$json['dataRectWidth'] = $totalWidth

$rowMap = [ordered]@{}
$merges = New-Object System.Collections.ArrayList
for ($r = 0; $r -lt $rowSpecs.Count; $r++) {
    $cells = [ordered]@{}
    foreach ($cell in $rowSpecs[$r].cells) {
        $item = [ordered]@{ text = $cell.text; style = $cell.style; height = $rowSpecs[$r].h }
        if ($null -ne $cell.merge) {
            $m = $cell.merge
            $item['merge'] = @($m[0], $m[1])
            [void]$merges.Add(($letters[$m[0]] + ($r + 1) + ':' + $letters[$m[1]] + ($r + 1)))
        }
        $cells.Add("$($cell.col)", $item)
    }
    $rowMap.Add("$r", [ordered]@{ height = $rowSpecs[$r].h; cells = $cells })
}
$rowMap.Add('len', $rowSpecs.Count)
$json['rows'] = $rowMap
$json['merges'] = @($merges)
$json['name'] = 'sheet1'
$json['styles'] = $styles
$json['area'] = [ordered]@{ sri = 0; sci = 0; eri = $rowSpecs.Count - 1; eci = $colWidths.Count - 1; width = $totalWidth; height = $rowSpecs[$rowSpecs.Count - 1].h }
$json['background'] = [ordered]@{ path = ''; repeat = 'no-repeat'; width = ''; height = '' }
$json['printConfig'] = [ordered]@{
    paper = 'A4'; width = 210; height = 297; definition = 1; isBackend = $false
    marginX = 8; marginY = 8; layout = 'portrait'; printCallBackUrl = ''
    paginationShow = $false; paginationLocation = 'middle'; paginationStart = 1
    headerFooterShow = $false; headerLocation = 'left'; headerText = ''
    footerLocation = 'left'; footerText = ''; fontsize = 28; rotationAngle = -45
    watermarkColor = '#d5d5d5'; watermarkText = '积木报表'; watermarkShow = $false
    printFootorFixBottom = $false
}
($json | ConvertTo-Json -Depth 40 -Compress) | Out-File -Encoding utf8 -NoNewline "$outDir\probe.json"
"probe written"
