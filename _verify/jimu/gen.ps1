# 生成积木报表导检单五套版式的 JSON 模板（输出到 hms-admin-api/src/main/resources/jmreport/guide/）
# 说明：积木报表是“栅格报表 + 单循环行”，双栏/分区靠“配对数据集 / 楼层数据集”实现。
$ErrorActionPreference = 'Stop'
$outDir = 'D:\DownLoad\hms-parent\hms-admin-api\src\main\resources\jmreport\guide'
if (-not (Test-Path $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }
$script:letters = 'ABCDEFGHIJ'

function New-Style([string]$align, [string]$valign, [double]$size, [bool]$bold, [string]$color, `
        [bool]$border, [string]$bg, [bool]$wrap, [string]$borderColor, [string]$borderStyle) {
    $s = [ordered]@{}
    if ($align) { $s['align'] = $align }
    if ($valign) { $s['valign'] = $valign }
    $font = [ordered]@{ size = $size; color = $color }
    if ($bold) { $font['bold'] = $true }
    $s['font'] = $font
    if ($bg) { $s['bgcolor'] = $bg }
    if ($wrap) { $s['textwrap'] = $true }
    if ($border) {
        $bc = if ($borderColor) { $borderColor } else { '#B9C6D2' }
        $bs = if ($borderStyle) { $borderStyle } else { 'thin' }
        $s['border'] = [ordered]@{
            top    = @($bs, $bc)
            right  = @($bs, $bc)
            bottom = @($bs, $bc)
            left   = @($bs, $bc)
        }
    }
    return $s
}

$styles = [ordered]@{}
$styles['base']       = New-Style 'left' 'middle' 10 $false '#000000' $false '' $false
$styles['brand']      = New-Style 'left' 'middle' 15 $true '#0B5C8A' $false '' $false
$styles['docTitle']   = New-Style 'right' 'middle' 15 $true '#0B5C8A' $false '' $false
$styles['brandEn']    = New-Style 'left' 'middle' 7.5 $false '#7A8B99' $false '' $false
$styles['meta']       = New-Style 'right' 'middle' 8 $false '#5A6B78' $false '' $false
$styles['label']      = New-Style 'left' 'middle' 8.5 $false '#6B7A87' $false '' $false
$styles['value']      = New-Style 'left' 'middle' 9.5 $false '#111111' $false '' $false
$styles['tip']        = New-Style 'left' 'middle' 8.5 $false '#7A5200' $false '#FFF8E1' $true
$styles['section']    = New-Style 'left' 'middle' 10.5 $true '#0B5C8A' $false '#E8F2F9' $false
$styles['th']         = New-Style 'center' 'middle' 9 $true '#1B3A4B' $true '#EFF3F7'
$styles['td']         = New-Style 'left' 'middle' 9 $false '#111111' $true '' $true
$styles['tdCenter']   = New-Style 'center' 'middle' 9 $false '#111111' $true '' $false
$styles['stamp']      = New-Style 'center' 'middle' 8.5 $false '#333333' $false '' $false
$styles['footer']     = New-Style 'left' 'middle' 7.5 $false '#6B7A87' $false '' $false
$styles['bar1']       = New-Style 'left' 'middle' 10 $true '#FFFFFF' $false '#58B2DC' $false
$styles['bar2']       = New-Style 'left' 'middle' 10 $true '#FFFFFF' $false '#00AA90' $false
$styles['bar3']       = New-Style 'left' 'middle' 10 $true '#FFFFFF' $false '#B481BB' $false
$styles['bar9']       = New-Style 'left' 'middle' 10 $true '#FFFFFF' $false '#8C9AA6' $false
$styles['cardMain']   = New-Style 'left' 'middle' 9.5 $true '#1B3A4B' $true '#F2F8FD' $true '#9CC3E0'
$styles['cardSub']    = New-Style 'left' 'middle' 8.5 $false '#33414D' $true '#FBFDFF' $true '#9CC3E0'
$styles['indexTitle'] = New-Style 'left' 'middle' 9.5 $true '#0B5C8A' $false '#E8F2F9' $false
$styles['indexLine']  = New-Style 'left' 'middle' 8.5 $false '#33414D' $false '' $false

$styleIndex = [ordered]@{}
$i = 0
foreach ($k in $styles.Keys) { $styleIndex[$k] = $i; $i++ }
$script:styleList = @($styles.Values)

# 单元格：@(列号, 文本, 样式名, 合并区间或 $null)
function NCell([int]$col, [string]$text, [string]$styleName, $merge) {
    return [ordered]@{ col = $col; text = $text; style = $styleName; merge = $merge }
}

function NRow([int]$h, $cells) {
    return [ordered]@{ h = $h; cells = @($cells) }
}

function Header-Rows([string]$mode) {
    if ($mode -eq 'compact') {
        # 双栏 / 卡片版式的列宽与标准版不同，信息区改成“两组宽值”，避免套餐、电话被截断
        return @(
            (NRow 34 @(
                    (NCell 0 '${guideMain.center_name}' 'brand' @(0, 4)),
                    (NCell 5 '体检导检单' 'docTitle' @(5, 7))
                )),
            (NRow 18 @(
                    (NCell 0 '${guideMain.center_name_en}' 'brandEn' @(0, 4)),
                    (NCell 5 '编号 ${guideMain.visit_no}  ·  ${guideMain.exam_date}' 'meta' @(5, 7))
                )),
            (NRow 24 @(
                    (NCell 0 '姓名' 'label' $null), (NCell 1 '${guideMain.name}' 'value' @(1, 3)),
                    (NCell 4 '类型' 'label' $null), (NCell 5 '${guideMain.exam_type_name}' 'value' @(5, 7))
                )),
            (NRow 24 @(
                    (NCell 0 '性别' 'label' $null), (NCell 1 '${guideMain.gender}' 'value' @(1, 3)),
                    (NCell 4 '套餐' 'label' $null), (NCell 5 '${guideMain.package_name}' 'value' @(5, 7))
                )),
            (NRow 24 @(
                    (NCell 0 '年龄' 'label' $null), (NCell 1 '${guideMain.age}' 'value' @(1, 3)),
                    (NCell 4 '电话' 'label' $null), (NCell 5 '${guideMain.phone}' 'value' @(5, 7))
                )),
            (NRow 24 @(
                    (NCell 0 '证件' 'label' $null), (NCell 1 '${guideMain.id_card_no}' 'value' @(1, 3)),
                    (NCell 4 '指引牌' 'label' $null), (NCell 5 '${guideMain.group_desc}' 'value' @(5, 7))
                )),
            (NRow 24 @(
                    (NCell 0 '单位' 'label' $null), (NCell 1 '${guideMain.company_name}' 'value' @(1, 7))
                ))
        )
    }
    return @(
        (NRow 34 @(
                (NCell 0 '${guideMain.center_name}' 'brand' @(0, 4)),
                (NCell 5 '体检导检单' 'docTitle' @(5, 7))
            )),
        (NRow 18 @(
                (NCell 0 '${guideMain.center_name_en}' 'brandEn' @(0, 4)),
                (NCell 5 '编号 ${guideMain.visit_no}  ·  ${guideMain.exam_date}' 'meta' @(5, 7))
            )),
        (NRow 24 @(
                (NCell 0 '姓名' 'label' $null), (NCell 1 '${guideMain.name}' 'value' @(1, 2)),
                (NCell 3 '性别' 'label' $null), (NCell 4 '${guideMain.gender}' 'value' $null),
                (NCell 5 '年龄' 'label' $null), (NCell 6 '${guideMain.age}' 'value' @(6, 7))
            )),
        (NRow 24 @(
                (NCell 0 '类型' 'label' $null), (NCell 1 '${guideMain.exam_type_name}' 'value' @(1, 2)),
                (NCell 3 '套餐' 'label' $null), (NCell 4 '${guideMain.package_name}' 'value' $null),
                (NCell 5 '电话' 'label' $null), (NCell 6 '${guideMain.phone}' 'value' @(6, 7))
            )),
        (NRow 24 @(
                (NCell 0 '证件' 'label' $null), (NCell 1 '${guideMain.id_card_no}' 'value' @(1, 2)),
                (NCell 3 '单位' 'label' $null), (NCell 4 '${guideMain.company_name}' 'value' $null),
                (NCell 5 '指引牌' 'label' $null), (NCell 6 '${guideMain.group_desc}' 'value' @(6, 7))
            ))
    )
}

function Tip-Row([string]$text) { return (NRow 30 @((NCell 0 $text 'tip' @(0, 7)))) }

function Stamp-Rows {
    return @(
        (NRow 34 @(
                (NCell 0 '分诊台审核（章）　　日期：　　月　　日' 'stamp' @(0, 3)),
                (NCell 4 '总检处审核（章）　　日期：　　月　　日' 'stamp' @(4, 7))
            )),
        (NRow 28 @(
                (NCell 0 '咨询电话 ${guideMain.center_tel}  ·  地址：${guideMain.center_addr}' 'footer' @(0, 5)),
                (NCell 6 '扫码查报告' 'footer' @(6, 7))
            ))
    )
}

function Build-Json($colWidths, $rows) {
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
    $json['rpbar'] = [ordered]@{ show = $true; pageSize = '500'; btnList = @() }
    $json['fillFormInfo'] = [ordered]@{ layout = [ordered]@{ direction = 'horizontal'; width = 200; height = 45 } }
    $json['fillFormStyle'] = 'default'
    $json['freezeLineColor'] = 'rgb(185, 185, 185)'
    $json['viewFitWidthRatio'] = 100
    $json['isViewFitWidth'] = $false
    $json['isViewContentHorizontalCenter'] = $false

    $totalWidth = 0
    $cols = [ordered]@{}
    for ($c = 0; $c -lt $colWidths.Count; $c++) {
        $cols.Add("$c", [ordered]@{ width = $colWidths[$c] })
        $totalWidth += $colWidths[$c]
    }
    $cols.Add('len', $colWidths.Count)
    $json['cols'] = $cols
    $json['dataRectWidth'] = $totalWidth

    $rowMap = [ordered]@{}
    $merges = New-Object System.Collections.ArrayList
    for ($r = 0; $r -lt $rows.Count; $r++) {
        $cells = [ordered]@{}
        foreach ($cell in $rows[$r].cells) {
            $col = $cell.col
            $item = [ordered]@{ text = $cell.text; style = $styleIndex[$cell.style]; height = $rows[$r].h }
            if ($null -ne $cell.merge) {
                $m = $cell.merge
                $item['merge'] = @(0, ($m[1] - $m[0]))  # 积木报表语义：[rowSpan-1, colSpan-1]
                $from = $script:letters[$m[0]] + ($r + 1)
                $to = $script:letters[$m[1]] + ($r + 1)
                [void]$merges.Add("$from`:$to")
            }
            $cells.Add("$col", $item)
        }
        $rowMap.Add("$r", [ordered]@{ height = $rows[$r].h; cells = $cells })
    }
    $rowMap.Add('len', $rows.Count)
    $json['rows'] = $rowMap
    $json['merges'] = @($merges)
    $json['name'] = 'sheet1'
    $json['styles'] = $script:styleList

    $last = $rows.Count - 1
    $json['area'] = [ordered]@{
        sri = 0; sci = 0; eri = $last; eci = $colWidths.Count - 1
        width = $totalWidth; height = $rows[$last].h
    }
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
    return ($json | ConvertTo-Json -Depth 40 -Compress)
}

$stdCols = @(46, 88, 88, 88, 70, 70, 64, 190)

# ---------- 1 标准表格 ----------
$rows = @()
$rows += Header-Rows 'compact'
$rows += Tip-Row '重要提示：空腹项目（抽血、腹部彩超）请于 10:00 前完成，检查前禁食 8~12 小时；腹部彩超需憋尿，检查前 30 分钟饮水约 500ml；全部完成后将本单交回导检台。'
$rows += (NRow 24 @((NCell 0 '检查项目（请按顺序逐项完成）' 'section' @(0, 7))))
$rows += (NRow 26 @(
        (NCell 0 '序号' 'th' $null),
        (NCell 1 '检查项目' 'th' @(1, 3)),
        (NCell 4 '科室 / 位置' 'th' @(4, 5)),
        (NCell 6 '完成' 'th' $null),
        (NCell 7 '医师签名' 'th' $null)
    ))
$rows += (NRow 32 @(
        (NCell 0 '#{guideItem.sort_no}' 'tdCenter' $null),
        (NCell 1 '#{guideItem.item_name}' 'td' @(1, 3)),
        (NCell 4 '#{guideItem.place}' 'td' @(4, 5)),
        (NCell 6 '#{guideItem.done}' 'tdCenter' $null),
        (NCell 7 '' 'td' $null)
    ))
$rows += Stamp-Rows
Build-Json $stdCols $rows | Out-File -Encoding utf8 -NoNewline "$outDir\guide-slip-std.json"

# ---------- 2 分区勾选 ----------
$zoneCols = @(46, 96, 96, 96, 66, 66, 56, 178)
$rows = @()
$rows += Header-Rows 'compact'
$rows += Tip-Row '提示：请按楼层顺序检查；空腹项目 10:00 前完成、禁食 8~12 小时；腹部彩超需憋尿。完成一项由医生勾选并签名。'
$floors = @(
    @{ title = '一楼 · 基础检查'; style = 'bar1'; ds = 'guideFloor1' },
    @{ title = '二楼 · 检验检查'; style = 'bar2'; ds = 'guideFloor2' },
    @{ title = '三楼 · 功能与影像'; style = 'bar3'; ds = 'guideFloor3' },
    @{ title = '其他项目'; style = 'bar9'; ds = 'guideFloor9' }
)
foreach ($f in $floors) {
    $rows += (NRow 24 @((NCell 0 $f.title $f.style @(0, 7))))
    $rows += (NRow 24 @(
            (NCell 0 '序号' 'th' $null),
            (NCell 1 '检查项目' 'th' @(1, 3)),
            (NCell 4 '位置' 'th' @(4, 5)),
            (NCell 6 '完成' 'th' $null),
            (NCell 7 '医师签名' 'th' $null)
        ))
    $rows += (NRow 30 @(
            (NCell 0 ('#{' + $f.ds + '.sort_no}') 'tdCenter' $null),
            (NCell 1 ('#{' + $f.ds + '.item_name}') 'td' @(1, 3)),
            (NCell 4 ('#{' + $f.ds + '.place}') 'td' @(4, 5)),
            (NCell 6 ('#{' + $f.ds + '.done}') 'tdCenter' $null),
            (NCell 7 '' 'td' $null)
        ))
}
$rows += (NRow 22 @((NCell 0 '按楼层顺序检查，全部完成后交回一楼导检台。' 'footer' @(0, 7))))
$rows += Stamp-Rows
Build-Json $zoneCols $rows | Out-File -Encoding utf8 -NoNewline "$outDir\guide-slip-zone.json"

# ---------- 3 时段行程 ----------
$tlCols = @(78, 78, 110, 110, 110, 78, 78, 108)
$rows = @()
$rows += Header-Rows 'compact'
$rows += Tip-Row '按时段参检可减少排队。空腹项目请 10:00 前完成，禁食 8~12 小时；迟到请到分诊台顺延。'
$rows += (NRow 26 @((NCell 0 '今日检查行程（按时间顺序）' 'section' @(0, 7))))
$rows += (NRow 24 @(
        (NCell 0 '时段' 'th' @(0, 1)),
        (NCell 2 '检查项目' 'th' @(2, 4)),
        (NCell 5 '科室 / 位置' 'th' @(5, 6)),
        (NCell 7 '完成' 'th' $null)
    ))
$rows += (NRow 34 @(
        (NCell 0 '#{guideItem.time_range}' 'tdCenter' @(0, 1)),
        (NCell 2 '#{guideItem.item_name}' 'td' @(2, 4)),
        (NCell 5 '#{guideItem.place}' 'td' @(5, 6)),
        (NCell 7 '#{guideItem.done}' 'tdCenter' $null)
    ))
$rows += Stamp-Rows
Build-Json $tlCols $rows | Out-File -Encoding utf8 -NoNewline "$outDir\guide-slip-timeline.json"

# ---------- 4 双栏紧凑 ----------
$cpCols = @(44, 118, 116, 52, 44, 118, 116, 52)
$rows = @()
$rows += Header-Rows 'compact'
$rows += Tip-Row '提示：请按序号逐项完成并签字；空腹项目 10:00 前完成、禁食 8~12 小时；腹部彩超需憋尿。'
$rows += (NRow 24 @((NCell 0 '检查项目清单（共 ${guideMain.item_count} 项）' 'section' @(0, 7))))
$rows += (NRow 24 @(
        (NCell 0 '序号' 'th' $null),
        (NCell 1 '检查项目' 'th' @(1, 2)),
        (NCell 3 '完成' 'th' $null),
        (NCell 4 '序号' 'th' $null),
        (NCell 5 '检查项目' 'th' @(5, 6)),
        (NCell 7 '完成' 'th' $null)
    ))
$rows += (NRow 30 @(
        (NCell 0 '#{guidePair.left_no}' 'tdCenter' $null),
        (NCell 1 '#{guidePair.left_item}' 'td' @(1, 2)),
        (NCell 3 '□' 'tdCenter' $null),
        (NCell 4 '#{guidePair.right_no}' 'tdCenter' $null),
        (NCell 5 '#{guidePair.right_item}' 'td' @(5, 6)),
        (NCell 7 '□' 'tdCenter' $null)
    ))
$rows += (NRow 24 @((NCell 0 '科室位置索引' 'indexTitle' @(0, 7))))
$rows += (NRow 20 @((NCell 0 '${guideMain.index_line1}' 'indexLine' @(0, 7))))
$rows += (NRow 20 @((NCell 0 '${guideMain.index_line2}' 'indexLine' @(0, 7))))
$rows += (NRow 20 @((NCell 0 '${guideMain.index_line3}' 'indexLine' @(0, 7))))
$rows += Stamp-Rows
Build-Json $cpCols $rows | Out-File -Encoding utf8 -NoNewline "$outDir\guide-slip-compact.json"

# ---------- 5 卡片清单 ----------
$cdCols = @(44, 132, 126, 58, 44, 132, 126, 58)
$rows = @()
$rows += Header-Rows 'compact'
$rows += Tip-Row '使用方法：每完成一项，由医生在卡片上勾选并签名；全部项目完成后交回导检台领取报告。'
$rows += (NRow 24 @((NCell 0 '检查项目核对卡' 'section' @(0, 7))))
$rows += (NRow 46 @(
        (NCell 0 '#{guidePair.left_no}　#{guidePair.left_item}' 'cardMain' @(0, 1)),
        (NCell 2 '#{guidePair.left_place}' 'cardSub' $null),
        (NCell 3 '□' 'cardSub' $null),
        (NCell 4 '#{guidePair.right_no}　#{guidePair.right_item}' 'cardMain' @(4, 5)),
        (NCell 6 '#{guidePair.right_place}' 'cardSub' $null),
        (NCell 7 '□' 'cardSub' $null)
    ))
$rows += (NRow 24 @((NCell 0 '左列先、右列后，按序号顺序检查' 'footer' @(0, 7))))
$rows += Stamp-Rows
Build-Json $cdCols $rows | Out-File -Encoding utf8 -NoNewline "$outDir\guide-slip-card.json"

Get-ChildItem $outDir | Select-Object Name, Length | Format-Table
