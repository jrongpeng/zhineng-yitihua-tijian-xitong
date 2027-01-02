$ErrorActionPreference = 'Stop'
$B = 'http://127.0.0.1:8079'
$login = Invoke-RestMethod -Uri "$B/admin/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes('{"username":"admin","password":"123456"}')) -ContentType 'application/json; charset=utf-8'
$H = @{ Authorization = "Bearer $($login.data.accessToken)" }

function PostJson($url, $obj, $headers) {
    $body = [Text.Encoding]::UTF8.GetBytes(($obj | ConvertTo-Json -Compress))
    if ($headers) { return Invoke-RestMethod -Uri $url -Method Post -Headers $headers -Body $body -ContentType 'application/json; charset=utf-8' }
    return Invoke-RestMethod -Uri $url -Method Post -Body $body -ContentType 'application/json; charset=utf-8'
}
function SetP($k, $v) {
    PostJson "$B/admin/v2/param/save" @{ key = $k; value = $v } $H | Out-Null
}

"=== 1. 未配置 AppID 时的微信能力 ==="
$s = (Invoke-RestMethod -Uri "$B/c/wx/status").data
"status.ready=$($s.ready) wxAuthEnabled=$($s.wxAuthEnabled)"
$a = Invoke-RestMethod -Uri "$B/c/wx/mp/authorize"
"authorize -> code=$($a.code) msg=$($a.message)"
$m = PostJson "$B/c/wx/miniapp/login" @{ code = 'fake' } $null
"miniapp/login -> code=$($m.code) msg=$($m.message)"
$d0 = PostJson "$B/c/wx/dev/login" @{ openid = 'o_sim_001' } $null
"dev/login(dev=0) -> code=$($d0.code) msg=$($d0.message)"

"=== 2. 配置测试号参数 + 打开联调通道 ==="
SetP 'c.end.appid' 'wx_test_demo_appid'
SetP 'c.end.appsecret' 'test_secret_value'
SetP 'c.end.base_url' 'http://localhost:5173'
SetP 'c.end.dev' '1'
$s2 = (Invoke-RestMethod -Uri "$B/c/wx/status").data
"status.ready=$($s2.ready) appidSet=$($s2.appidSet) secretSet=$($s2.secretSet) devEnabled=$($s2.devEnabled) missing=$($s2.missing -join ',')"

"=== 3. 网页授权链接 ==="
$au = Invoke-RestMethod -Uri "$B/c/wx/mp/authorize?redirect=$([uri]::EscapeDataString('http://localhost:5173/c-report.html'))"
"authorize -> code=$($au.code)"
"authUrl=$($au.data.authUrl)"
"stateLen=$($au.data.state.Length)"
$bad = Invoke-RestMethod -Uri "$B/c/wx/mp/authorize?redirect=$([uri]::EscapeDataString('https://evil.example.com/x'))"
"越权 redirect -> code=$($bad.code) msg=$($bad.message)"

"=== 4. 真实调用微信换 openid（假 AppID 应报错，不得伪造）==="
$cb = Invoke-RestMethod -Uri "$B/c/wx/mp/callback?code=fakecode&state=$($au.data.state)"
"callback -> code=$($cb.code) msg=$($cb.message)"
$mini = PostJson "$B/c/wx/miniapp/login" @{ code = 'fakecode' } $null
"miniapp/login -> code=$($mini.code) msg=$($mini.message)"

"=== 5. 联调通道：模拟 openid → 绑定 → 免验登录 ==="
$L1 = PostJson "$B/c/wx/dev/login" @{ openid = 'o_sim_001' } $null
"dev/login#1 -> code=$($L1.code) bound=$($L1.data.bound) needBind=$($L1.data.needBind) ticket=$($L1.data.ticket)"
$badBind = PostJson "$B/c/wx/bind" @{ ticket = $L1.data.ticket; no = 'TJ202612290010'; phone4 = '9999' } $null
"bind(错误手机号) -> code=$($badBind.code) msg=$($badBind.message)"
$bd = PostJson "$B/c/wx/bind" @{ ticket = $L1.data.ticket; no = 'TJ202612290010'; phone4 = '0020' } $null
"bind(正确) -> code=$($bd.code) no=$($bd.data.no) name=$($bd.data.nameMasked) tokenLen=$($bd.data.token.Length)"
$tok = $bd.data.token
$data = Invoke-RestMethod -Uri "$B/c/report/data?token=$tok"
"report/data -> code=$($data.code) no=$($data.data.no) status=$($data.data.reportStatusName) items=$($data.data.items.Count)"
$L2 = PostJson "$B/c/wx/dev/login" @{ openid = 'o_sim_001' } $null
"dev/login#2(同 openid) -> bound=$($L2.data.bound) needBind=$($L2.data.needBind) no=$($L2.data.no) name=$($L2.data.nameMasked)"
$tok2 = $L2.data.token
$data2 = Invoke-RestMethod -Uri "$B/c/report/data?token=$tok2"
"免验令牌取报告 -> code=$($data2.code) no=$($data2.data.no)"
$L3 = PostJson "$B/c/wx/dev/login" @{ openid = 'o_sim_002' } $null
"dev/login#3(另一个微信) -> bound=$($L3.data.bound) needBind=$($L3.data.needBind)"

"=== 6. 解绑 ==="
$ub = PostJson "$B/c/wx/unbind" @{ openid = 'o_sim_001' } $null
"unbind -> removed=$($ub.data.removed)"
$L4 = PostJson "$B/c/wx/dev/login" @{ openid = 'o_sim_001' } $null
"dev/login#4(解绑后) -> bound=$($L4.data.bound) needBind=$($L4.data.needBind)"

"=== 7. 关闭联调通道 → 参数还原 ==="
SetP 'c.end.dev' '0'
$d5 = PostJson "$B/c/wx/dev/login" @{ openid = 'o_sim_001' } $null
"dev/login(dev=0) -> code=$($d5.code) msg=$($d5.message)"
SetP 'c.end.appid' ''
SetP 'c.end.appsecret' ''
SetP 'c.end.base_url' ''
$s3 = (Invoke-RestMethod -Uri "$B/c/wx/status").data
"还原后 status.ready=$($s3.ready) appidSet=$($s3.appidSet) devEnabled=$($s3.devEnabled)"
