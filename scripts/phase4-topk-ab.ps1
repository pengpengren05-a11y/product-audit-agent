<#
phase4-topk-ab.ps1 — 阶段 4 top-k A/B 与规则命中冒烟

用法（PowerShell 7）：
  $env:DEEPSEEK_API_KEY='你的key'
  mvn -q -DskipTests package                     # 只需执行一次
  .\scripts\phase4-topk-ab.ps1 -TopK 3
  .\scripts\phase4-topk-ab.ps1 -TopK 6

产物：
  logs\topk-<N>-app.log      应用标准输出
  logs\topk-<N>.json         四条样本的结构化结果（decision / citedRules / 耗时）

说明：
  - 用 java -jar 直接起单进程，便于干净停止，不残留 mvn 子进程
  - top-k 通过命令行参数覆盖 --audit.rag.top-k，不改 application.yml
  - 四条样本：服装合规 / 美妆违规 / 食品违规 / 规则命中（验证短路路径与 ruleVersion）
#>

param(
    [int]$TopK = 3,
    [int]$Port = 8081
)

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

$root = Split-Path -Parent $PSScriptRoot
$jar  = Join-Path $root 'target\product-audit-agent-1.0.0-SNAPSHOT.jar'

Write-Host ("环境自检: PSVersion={0}  项目根={1}" -f $PSVersionTable.PSVersion, $root) -ForegroundColor DarkGray
Write-Host ("  jar: {0}  (存在={1}, 大小={2})" -f $jar, (Test-Path -LiteralPath $jar), $(if (Test-Path -LiteralPath $jar) { "{0:N1} MB" -f ((Get-Item -LiteralPath $jar).Length / 1MB) } else { 'n/a' })) -ForegroundColor DarkGray
Write-Host ("  DEEPSEEK_API_KEY: 已设置={0}  长度={1}" -f (-not [string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)), $env:DEEPSEEK_API_KEY.Length) -ForegroundColor DarkGray

if (-not (Test-Path -LiteralPath $jar)) {
    throw "未找到 $jar，请先执行：mvn -q -DskipTests package"
}
if ([string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) {
    throw '请先在本终端设置 DEEPSEEK_API_KEY（新开终端需要重新设置）'
}

$logDir = Join-Path $root 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$appLog = Join-Path $logDir "topk-$TopK-app.log"
$appErr = Join-Path $logDir "topk-$TopK-app.err.log"
$outJson = Join-Path $logDir "topk-$TopK.json"

foreach ($f in @($appLog, $appErr, $outJson)) {
    if (Test-Path -LiteralPath $f) {
        try { Remove-Item -LiteralPath $f -Force -ErrorAction Stop }
        catch { Write-Host ("  警告：{0} 被占用无法删除，本次写入将失败" -f $f) -ForegroundColor Yellow }
    }
}

function Test-Port([int]$p) {
    try {
        $c = [System.Net.Sockets.TcpClient]::new()
        $c.Connect('127.0.0.1', $p)
        $c.Close()
        return $true
    } catch { return $false }
}

if (-not (Test-Port 6379)) {
    throw 'Redis 6379 未就绪：请先启动 Docker Desktop 与 local-redis 容器，再重跑本脚本'
}

Write-Host "启动实例: port=$Port top-k=$TopK" -ForegroundColor Cyan
$proc = Start-Process -FilePath 'java' `
    -ArgumentList @('-jar', $jar, "--server.port=$Port", "--audit.rag.top-k=$TopK") `
    -RedirectStandardOutput $appLog -RedirectStandardError $appErr `
    -PassThru -WindowStyle Hidden

$ready = $false
for ($i = 0; $i -lt 120; $i++) {
    Start-Sleep -Milliseconds 500
    if ($proc.HasExited) { break }
    if (Test-Port $Port) { $ready = $true; break }
}
if (-not $ready) {
    if (-not $proc.HasExited) { $proc.Kill() }
    $tail = Get-Content -LiteralPath $appLog -Tail 30 -ErrorAction SilentlyContinue
    throw "实例未在 60s 内就绪。日志尾部：`n$($tail -join "`n")"
}

$uri = "http://localhost:$Port/api/product-audit"
$samples = @(
    @{ name = '服装-合规';     body = @{ title = '纯棉圆领短袖T恤';   description = '100%棉，180g克重，常规版型，水洗不变形，纤维含量100%棉';                                  category = '服装' } },
    @{ name = '美妆-违规';     body = @{ title = '7天美白祛斑精华';  description = '医美级配方，7天淡化色斑，可治疗痘痘肌，祛斑效果显著';                                        category = '个护美妆' } },
    @{ name = '食品-违规';     body = @{ title = '养生代餐粉';       description = '增强免疫力，改善睡眠，辅助降三高，可替代药物治疗';                                            category = '食品饮料' } },
    @{ name = '规则命中-短路'; body = @{ title = '国家级认证空气净化器'; description = '全网第一净化率，最高级滤芯';                                                              category = '服装' } }
)

$results = @()
foreach ($s in $samples) {
    $json = $s.body | ConvertTo-Json -Compress
    $bytes = [Text.Encoding]::UTF8.GetBytes($json)
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try {
        $resp = Invoke-WebRequest -Uri $uri -Method Post -ContentType 'application/json; charset=utf-8' -Body $bytes -TimeoutSec 60 -UseBasicParsing
        $sw.Stop()
        # PS 5.1 的 Invoke-WebRequest 会按 Latin-1 解码文本，中文变乱码。
        # 这里把 Latin-1 还原成字节再按 UTF-8 解码，reason 才可读。
        $txt = [Text.Encoding]::UTF8.GetString([Text.Encoding]::GetEncoding(28591).GetBytes($resp.Content))
        $r = $txt | ConvertFrom-Json
        $cited = @()
        if ($r.citedRules) { $cited = @($r.citedRules | ForEach-Object { $_.ruleId }) }
        $results += [pscustomobject]@{
            sample        = $s.name
            httpStatus    = 200
            decision      = $r.decision
            source        = $r.source
            status        = $r.status
            ruleVersion   = $r.ruleVersion
            citedCount    = $cited.Count
            citedRules    = ($cited -join ',')
            path          = ($r.executionPath -join ' > ')
            costTimeMs    = $r.costTimeMs
            wallMs        = $sw.ElapsedMilliseconds
            reason        = $r.reason
            traceId       = $r.traceId
        }
    } catch {
        $sw.Stop()
        $results += [pscustomobject]@{
            sample = $s.name; httpStatus = $_.Exception.Response.StatusCode.value__; decision = $null
            source = $null; status = $null; ruleVersion = $null; citedCount = 0; citedRules = ''
            path = ''; costTimeMs = $null; wallMs = $sw.ElapsedMilliseconds
            reason = $_.ErrorDetails.Message; traceId = $null
        }
    }
}

if (-not $proc.HasExited) { $proc.Kill() }
Start-Sleep -Milliseconds 500

$logText = Get-Content -LiteralPath $appLog -Raw -ErrorAction SilentlyContinue
$warnCategory = ([regex]::Matches($logText, '类目不在知识库覆盖范围')).Count
$warnIllegal  = ([regex]::Matches($logText, '非法 citedRuleIds')).Count
$warnConf     = ([regex]::Matches($logText, '非法 confidence')).Count

$summary = [pscustomobject]@{
    topK            = $TopK
    port            = $Port
    ruleVersionSets = @($results | ForEach-Object { $_.ruleVersion } | Sort-Object -Unique)
    warnCategory    = $warnCategory
    warnIllegal     = $warnIllegal
    warnConfidence  = $warnConf
    totalWallMs     = [int](($results | Measure-Object -Property wallMs -Sum).Sum)
    samples         = $results
}
$summary | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $outJson -Encoding utf8

Write-Host ''
$results | Format-Table sample, decision, source, status, ruleVersion, citedCount, path, costTimeMs, wallMs -AutoSize | Out-String | Write-Host
Write-Host ("告警统计: 类目未覆盖={0}  非法citedRuleIds={1}  非法confidence={2}" -f $warnCategory, $warnIllegal, $warnConf)
Write-Host ("结果已写入: {0}" -f $outJson) -ForegroundColor Green
