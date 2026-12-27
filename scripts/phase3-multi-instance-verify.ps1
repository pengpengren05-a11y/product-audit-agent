# product-audit-agent phase3 multi-instance verification
$ErrorActionPreference = "Stop"

$App1 = "http://localhost:8081"
$App2 = "http://localhost:8082"
$RedisContainer = "local-redis"
$Results = New-Object System.Collections.ArrayList

function Add-Result {
    param([string]$Id, [string]$Name, [bool]$Pass, [string]$Detail)
    $r = [pscustomobject]@{
        Case   = $Id
        Name   = $Name
        Result = if ($Pass) { "PASS" } else { "FAIL" }
        Detail = $Detail
    }
    [void]$Results.Add($r)
    Write-Host "[$($r.Result)] $Id $Name - $Detail"
}

function Invoke-Redis {
    param([string[]]$RedisArgs)
    $out = & docker exec $RedisContainer redis-cli @RedisArgs 2>&1
    return ($out -join "`n").Trim()
}

function Get-Ver {
    param([string]$TraceId)
    return Invoke-Redis @("get", "audit:state:{$TraceId}:ver")
}

function Set-Ver {
    param([string]$TraceId, [string]$Value)
    return Invoke-Redis @("set", "audit:state:{$TraceId}:ver", $Value)
}

function Get-TtlPair {
    param([string]$TraceId)
    $dataTtl = Invoke-Redis @("ttl", "audit:state:{$TraceId}")
    $verTtl = Invoke-Redis @("ttl", "audit:state:{$TraceId}:ver")
    return @{ data = $dataTtl; ver = $verTtl }
}

function Invoke-CreateAudit {
    param([string]$BaseUrl, [string]$ProductId)
    $body = @{
        productId   = $ProductId
        title       = "test cream"
        description = "mild formula for daily care"
        category    = "beauty"
        price       = 129.0
    } | ConvertTo-Json -Compress

    try {
        $resp = Invoke-WebRequest -Uri "$BaseUrl/api/product-audit" `
            -Method Post -ContentType "application/json; charset=utf-8" `
            -Body $body -UseBasicParsing
        return [pscustomobject]@{
            Code = [int]$resp.StatusCode
            Body = $resp.Content | ConvertFrom-Json
        }
    } catch {
        $code = $_.Exception.Response.StatusCode.value__
        $reader = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
        $content = $reader.ReadToEnd()
        return [pscustomobject]@{ Code = $code; Body = $content }
    }
}

function Invoke-Resume {
    param([string]$BaseUrl, [string]$TraceId)
    $body = @{
        decision   = "PASS"
        comment    = "manual pass"
        reviewerId = "reviewer-script"
    } | ConvertTo-Json -Compress

    try {
        $resp = Invoke-WebRequest -Uri "$BaseUrl/api/product-audit/$TraceId/resume" `
            -Method Post -ContentType "application/json; charset=utf-8" `
            -Body $body -UseBasicParsing
        return [pscustomobject]@{
            Code = [int]$resp.StatusCode
            Body = $resp.Content | ConvertFrom-Json
        }
    } catch {
        $code = $_.Exception.Response.StatusCode.value__
        $reader = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
        $content = $reader.ReadToEnd()
        $parsed = $null
        try { $parsed = $content | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ Code = $code; Body = $parsed; Raw = $content }
    }
}

Write-Host "=============================================="
Write-Host "phase3 multi-instance verify start"
Write-Host "App1=$App1 App2=$App2 Redis=$RedisContainer"
Write-Host "=============================================="

# Case 1: single instance resume, ver 1 -> 2
$t1 = $null
$verAfter1 = $null
$create1 = Invoke-CreateAudit -BaseUrl $App1 -ProductId "p-verify-1"
if ($create1.Code -ne 200 -or $create1.Body.status -ne "SUSPENDED") {
    Add-Result "1" "single resume" $false "create failed: code=$($create1.Code) status=$($create1.Body.status)"
} else {
    $t1 = $create1.Body.traceId
    $verBefore = Get-Ver $t1
    $res1 = Invoke-Resume -BaseUrl $App1 -TraceId $t1
    $verAfter1 = Get-Ver $t1
    $pass = ($res1.Code -eq 200) -and ($res1.Body.status -eq "COMPLETED") -and ($verBefore -eq "1") -and ($verAfter1 -eq "2")
    Add-Result "1" "single resume" $pass "traceId=$t1 code=$($res1.Code) status=$($res1.Body.status) ver=$verBefore->$verAfter1"
}

# Case 2: duplicate resume on completed ticket
if ($t1 -and $verAfter1 -eq "2") {
    $res2 = Invoke-Resume -BaseUrl $App1 -TraceId $t1
    $ver2 = Get-Ver $t1
    $pass = ($res2.Code -eq 409) -and ($ver2 -eq "2")
    Add-Result "2" "duplicate resume" $pass "traceId=$t1 code=$($res2.Code) ver=$ver2"
} else {
    Add-Result "2" "duplicate resume" $false "case 1 not passed"
}

# Case 3: two instances concurrent resume
$create3 = Invoke-CreateAudit -BaseUrl $App1 -ProductId "p-verify-3"
if ($create3.Code -ne 200 -or $create3.Body.status -ne "SUSPENDED") {
    Add-Result "3" "two-instance concurrent resume" $false "create failed"
} else {
    $t3 = $create3.Body.traceId
    $verBefore3 = Get-Ver $t3

    $job1 = Start-Job -ScriptBlock {
        param($url, $tid)
        try {
            $body = @{ decision="PASS"; comment="job1"; reviewerId="r1" } | ConvertTo-Json -Compress
            $r = Invoke-WebRequest -Uri "$url/api/product-audit/$tid/resume" -Method Post -ContentType "application/json; charset=utf-8" -Body $body -UseBasicParsing
            return @{ Code = [int]$r.StatusCode; Body = $r.Content }
        } catch {
            return @{ Code = [int]$_.Exception.Response.StatusCode.value__; Body = $_.Exception.Message }
        }
    } -ArgumentList $App1, $t3

    $job2 = Start-Job -ScriptBlock {
        param($url, $tid)
        try {
            $body = @{ decision="PASS"; comment="job2"; reviewerId="r2" } | ConvertTo-Json -Compress
            $r = Invoke-WebRequest -Uri "$url/api/product-audit/$tid/resume" -Method Post -ContentType "application/json; charset=utf-8" -Body $body -UseBasicParsing
            return @{ Code = [int]$r.StatusCode; Body = $r.Content }
        } catch {
            return @{ Code = [int]$_.Exception.Response.StatusCode.value__; Body = $_.Exception.Message }
        }
    } -ArgumentList $App2, $t3

    Wait-Job $job1, $job2 | Out-Null
    $r1 = Receive-Job $job1
    $r2 = Receive-Job $job2
    Remove-Job $job1, $job2

    $codes = @($r1.Code, $r2.Code) | Sort-Object
    $verAfter3 = Get-Ver $t3
    $successCount = @($codes | Where-Object { $_ -eq 200 }).Count
    $conflictCount = @($codes | Where-Object { $_ -eq 409 }).Count
    $pass = ($successCount -eq 1) -and ($conflictCount -eq 1) -and ($verBefore3 -eq "1") -and ($verAfter3 -eq "2")
    Add-Result "3" "two-instance concurrent resume" $pass "traceId=$t3 codes=$($codes -join ',') ver=$verBefore3->$verAfter3"
}

# Case 4: version jump to 999, resume must be 409 (CAS interception)
$create4 = Invoke-CreateAudit -BaseUrl $App1 -ProductId "p-verify-4"
if ($create4.Code -ne 200 -or $create4.Body.status -ne "SUSPENDED") {
    Add-Result "4" "version jump CAS" $false "create failed"
} else {
    $t4 = $create4.Body.traceId
    Set-Ver -TraceId $t4 -Value "999" | Out-Null
    $verBefore4 = Get-Ver $t4
    $res4 = Invoke-Resume -BaseUrl $App1 -TraceId $t4
    $verAfter4 = Get-Ver $t4
    $errMsg = if ($res4.Body -is [string]) { $res4.Body } elseif ($res4.Body) { $res4.Body.error } else { $res4.Raw }
    $pass = ($res4.Code -eq 409) -and ($verBefore4 -eq "999") -and ($verAfter4 -eq "999")
    Add-Result "4" "version jump CAS" $pass "traceId=$t4 code=$($res4.Code) ver=$verBefore4->$verAfter4 error=$errMsg"
}

# Case 6: TTL consistency
$create6 = Invoke-CreateAudit -BaseUrl $App1 -ProductId "p-verify-6"
if ($create6.Code -ne 200 -or $create6.Body.status -ne "SUSPENDED") {
    Add-Result "6" "TTL consistency" $false "create failed"
} else {
    $t6 = $create6.Body.traceId
    $ttl = Get-TtlPair $t6
    $d = [int]$ttl.data
    $v = [int]$ttl.ver
    $pass = ($d -gt 0) -and ($v -gt 0) -and ([Math]::Abs($d - $v) -le 1)
    Add-Result "6" "TTL consistency" $pass "traceId=$t6 dataTtl=$d verTtl=$v"
}

# Case 7: ver monotonic increment
$verOk = $true
$details = @()
for ($i = 0; $i -lt 2; $i++) {
    $c = Invoke-CreateAudit -BaseUrl $App1 -ProductId "p-verify-7-$i"
    if ($c.Code -ne 200 -or $c.Body.status -ne "SUSPENDED") {
        $verOk = $false
        $details += "create fail"
        continue
    }
    $t = $c.Body.traceId
    $vb = Get-Ver $t
    $r = Invoke-Resume -BaseUrl $App1 -TraceId $t
    $va = Get-Ver $t
    if (-not ($r.Code -eq 200 -and $vb -eq "1" -and $va -eq "2")) {
        $verOk = $false
        $details += "trace=$t code=$($r.Code) ver=$vb->$va"
    } else {
        $details += "trace=$t ver=1->2"
    }
}
Add-Result "7" "ver monotonic" $verOk ($details -join "; ")

Write-Host ""
Write-Host "[SKIP/MANUAL] Case 5 lock expiry double write: need a resume to exceed 15s lock TTL."

Write-Host ""
Write-Host "================ SUMMARY ================"
$Results | Format-Table -AutoSize
$failCount = @($Results | Where-Object { $_.Result -eq "FAIL" }).Count
Write-Host "PASS=$(@($Results | Where-Object { $_.Result -eq 'PASS' }).Count) FAIL=$failCount"
if ($failCount -gt 0) { exit 1 } else { exit 0 }