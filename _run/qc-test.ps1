$ErrorActionPreference = 'Stop'
$B = 'http://127.0.0.1:8079'
$login = Invoke-RestMethod -Uri "$B/admin/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}')) -ContentType 'application/json; charset=utf-8'
$H = @{ Authorization = "Bearer $($login.data.accessToken)" }

function PostJson($url, $obj) {
    $body = [Text.Encoding]::UTF8.GetBytes(($obj | ConvertTo-Json -Compress))
    return Invoke-RestMethod -Uri $url -Method Post -Headers $H -Body $body -ContentType 'application/json; charset=utf-8'
}
function GetJson($url) { return Invoke-RestMethod -Uri $url -Headers $H }

"=== 1. 空库 KPI ==="
$s0 = (GetJson "$B/admin/v2/qc/summary").data
"summary -> material=$($s0.materialCount) monthPoints=$($s0.monthPoints) out=$($s0.monthOut) pending=$($s0.pendingHandle) rate=$($s0.inControlRate)"

"=== 2. 建两个质控品 ==="
$m1 = PostJson "$B/admin/v2/qc/material/save" @{ deptName = '生化'; itemCode = 'GLU'; itemName = '葡萄糖'; batchNo = 'QC2027-01'; level = '2'; targetValue = 5.5; sdValue = 0.2; unit = 'mmol/L'; expireDate = '2027-06-30' }
"GLU material id=$($m1.data.id) code=$($m1.code)"
$m2 = PostJson "$B/admin/v2/qc/material/save" @{ deptName = '血常规'; itemCode = 'WBC'; itemName = '白细胞计数'; batchNo = 'QC2027-02'; level = '2'; targetValue = 6.0; sdValue = 0.5; unit = '10^9/L' }
"WBC material id=$($m2.data.id)"
$bad = PostJson "$B/admin/v2/qc/material/save" @{ itemName = '无效项'; targetValue = 1; sdValue = 0 }
"SD=0 -> code=$($bad.code) msg=$($bad.message)"
$list = (GetJson "$B/admin/v2/qc/material/list?page=1&size=10").data
"list -> total=$($list.total) rows=$($list.list.Count) first=$($list.list[0].itemName)/$($list.list[0].targetValue)±$($list.list[0].sdValue)"

$gid = $m1.data.id
$wid = $m2.data.id

function Pt($mid, $val) {
    $r = PostJson "$B/admin/v2/qc/point/save" @{ materialId = $mid; pointValue = $val; operator = 'qc_tester'; remark = '规则验证' }
    return $r.data
}

"=== 3. GLU 依次录点（构造 Westgard 场景）==="
$seq = @(5.6, 6.0, 6.02, 6.2, 5.0, 5.8, 5.8, 5.8, 5.8)
$i = 0
foreach ($v in $seq) {
    $i++
    $d = Pt $gid $v
    "  #$i 值=$v z=$($d.zScore) status=$($d.status) rules=[$($d.hitRules)]"
}

"=== 4. WBC 录 10 个连续同侧点（触发 10x）==="
$j = 0
foreach ($v in @(6.15,6.15,6.15,6.15,6.15,6.15,6.15,6.15,6.15,6.15)) {
    $j++
    $d = Pt $wid $v
    if ($j -ge 8) { "  #$j z=$($d.zScore) status=$($d.status) rules=[$($d.hitRules)]" }
}

"=== 5. 质控点清单与失控处理 ==="
$pl = (GetJson "$B/admin/v2/qc/point/list?materialId=$gid&page=1&size=50").data
"point/list -> total=$($pl.total) 失控=$((($pl.list | Where-Object { $_.status -eq 'OUT_OF_CONTROL' })).Count)"
$out1 = ($pl.list | Where-Object { $_.status -eq 'OUT_OF_CONTROL' })[0]
"首条失控 id=$($out1.id) rules=$($out1.hitRules) handleStatus=[$($out1.handleStatus)]"
$h1 = PostJson "$B/admin/v2/qc/point/handle" @{ id = $out1.id; handleAction = '更换新批号校准品重新校准并复测，连续 3 点在控'; handleBy = 'qc_tester' }
"handle -> code=$($h1.code) handled=$($h1.data.handled)"
$h2 = PostJson "$B/admin/v2/qc/point/handle" @{ id = $out1.id; handleAction = '重复处理' }
"重复处理 -> code=$($h2.code) msg=$($h2.message)"

"=== 6. L-J 控制图数据 ==="
$ch = (GetJson "$B/admin/v2/qc/chart?materialId=$gid&days=30").data
"chart -> item=$($ch.material.itemName) target=$($ch.material.target) sd=$($ch.material.sd) points=$($ch.points.Count)"
"lines -> target=$($ch.lines.target) +1sd=$($ch.lines.plus1) +2sd=$($ch.lines.plus2) +3sd=$($ch.lines.plus3) -3sd=$($ch.lines.minus3)"

"=== 7. KPI 复查 ==="
$s1 = (GetJson "$B/admin/v2/qc/summary").data
"summary -> material=$($s1.materialCount) monthPoints=$($s1.monthPoints) out=$($s1.monthOut) pending=$($s1.pendingHandle) rate=$($s1.inControlRate)"

"=== 8. 参数校验负例 ==="
$e1 = PostJson "$B/admin/v2/qc/point/save" @{ materialId = 1; pointValue = 5 }
"不存在质控品 -> code=$($e1.code) msg=$($e1.message)"
$e2 = PostJson "$B/admin/v2/qc/point/save" @{ materialId = $gid }
"缺点值 -> code=$($e2.code) msg=$($e2.message)"
$e3 = PostJson "$B/admin/v2/qc/material/save" @{ itemName = '缺靶值'; sdValue = 1 }
"缺靶值 -> code=$($e3.code) msg=$($e3.message)"
