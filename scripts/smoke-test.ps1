<#
.SYNOPSIS
  Checks that a running ResearchDesk works end to end.

.DESCRIPTION
  Without -Live, only free checks run: health, web page, API key handling, usage. No Anthropic credits are spent.
  With -Live, it also runs one real research job (about $0.20-$0.45 of Anthropic credits) and waits for its report.

.EXAMPLE
  .\scripts\smoke-test.ps1 -BaseUrl http://localhost:8080 -ApiKey rd_...
.EXAMPLE
  .\scripts\smoke-test.ps1 -BaseUrl https://researchdesk.onrender.com -ApiKey rd_... -Live
#>
param(
    [string] $BaseUrl = "http://localhost:8080",
    [string] $ApiKey = "",
    [switch] $Live,
    [string] $Question = "What are passkeys, and how do they replace passwords? Cover security and adoption.",
    [int] $TimeoutMinutes = 10
)

$ErrorActionPreference = "Stop"
$BaseUrl = $BaseUrl.TrimEnd("/")
$script:failures = 0

function Write-Result([string] $name, [bool] $ok, [string] $detail = "") {
    if ($ok) { Write-Host "  PASS  $name" -ForegroundColor Green }
    else { Write-Host "  FAIL  $name  $detail" -ForegroundColor Red; $script:failures++ }
}

# Returns @{ Status; Body; Headers } without throwing on HTTP errors (works in Windows PowerShell 5.1 and 7).
function Invoke-Api([string] $method, [string] $path, [hashtable] $headers = @{}, $body = $null) {
    $params = @{ Method = $method; Uri = "$BaseUrl$path"; Headers = $headers; UseBasicParsing = $true }
    if ($null -ne $body) {
        $params.Body = [System.Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Compress))
        $params.ContentType = "application/json; charset=utf-8"
    }
    try {
        $response = Invoke-WebRequest @params
        $status = [int] $response.StatusCode
        $content = $response.Content
        # Windows PowerShell 5.1 returns bytes for content types it does not know as text
        if ($content -is [byte[]]) { $content = [System.Text.Encoding]::UTF8.GetString($content) }
        $responseHeaders = $response.Headers
    } catch {
        if ($null -eq $_.Exception.Response) { throw }
        $status = [int] $_.Exception.Response.StatusCode
        $responseHeaders = $_.Exception.Response.Headers
        $content = $_.ErrorDetails.Message
        if (-not $content) {
            try {
                $reader = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
                $content = $reader.ReadToEnd()
            } catch { $content = "" }
        }
    }
    $json = $null
    if ($content) { try { $json = $content | ConvertFrom-Json } catch { $json = $null } }
    return @{ Status = $status; Body = $json; Raw = $content; Headers = $responseHeaders }
}

$auth = @{}
if ($ApiKey) { $auth = @{ Authorization = "Bearer $ApiKey" } }

Write-Host "ResearchDesk smoke test against $BaseUrl" -ForegroundColor Cyan

$health = Invoke-Api GET "/actuator/health"
Write-Result "health check is UP" ($health.Status -eq 200 -and $health.Body.status -eq "UP") "HTTP $($health.Status) $($health.Raw)"

$page = Invoke-Api GET "/"
Write-Result "web page loads" ($page.Status -eq 200 -and $page.Raw -match "ResearchDesk") "HTTP $($page.Status)"

$noKey = Invoke-Api GET "/api/v1/jobs"
$accessEnabled = $noKey.Status -eq 401
if ($accessEnabled) {
    Write-Result "a request without an API key is refused (401)" $true
    $badKey = Invoke-Api GET "/api/v1/jobs" @{ Authorization = "Bearer rd_not-a-real-key" }
    Write-Result "a wrong API key is refused (401)" ($badKey.Status -eq 401) "HTTP $($badKey.Status)"
    if (-not $ApiKey) {
        Write-Host "  SKIP  the rest: access is enabled, pass -ApiKey to test with a real caller" -ForegroundColor Yellow
        exit $(if ($script:failures) { 1 } else { 0 })
    }
} else {
    Write-Host "  NOTE  access is disabled on this server (ACCESS_ENABLED=false): no API key needed" -ForegroundColor Yellow
}

$jobs = Invoke-Api GET "/api/v1/jobs" $auth
Write-Result "the caller's job list is readable" ($jobs.Status -eq 200) "HTTP $($jobs.Status) $($jobs.Raw)"

if ($accessEnabled) {
    $usage = Invoke-Api GET "/api/v1/usage" $auth
    Write-Result "usage and limits are readable" ($usage.Status -eq 200 -and $null -ne $usage.Body.dailyBudgetUsd) "HTTP $($usage.Status)"
    if ($usage.Status -eq 200) {
        Write-Host ("        caller {0}: spent `${1:N2} of `${2:N2} today" -f $usage.Body.clientId, $usage.Body.spentUsd, $usage.Body.dailyBudgetUsd)
    }
}

$blank = Invoke-Api POST "/api/v1/jobs/research" $auth @{ question = "   " }
Write-Result "a blank question is refused before anything runs (400)" ($blank.Status -eq 400) "HTTP $($blank.Status)"

if (-not $Live) {
    Write-Host "  SKIP  live research run: add -Live to spend about `$0.20-`$0.45 on one real report" -ForegroundColor Yellow
} else {
    Write-Host "  ...   live research run: submitting one job" -ForegroundColor Cyan
    $submitted = Invoke-Api POST "/api/v1/jobs/research" $auth @{ question = $Question }
    Write-Result "the job is accepted at once (202)" ($submitted.Status -eq 202) "HTTP $($submitted.Status) $($submitted.Raw)"
    if ($submitted.Status -eq 202) {
        $id = $submitted.Body.id
        $deadline = (Get-Date).AddMinutes($TimeoutMinutes)
        $started = Get-Date
        do {
            Start-Sleep -Seconds 5
            $job = Invoke-Api GET "/api/v1/jobs/$id" $auth
            $status = $job.Body.status
            Write-Host ("        {0} after {1:N0} s" -f $status, ((Get-Date) - $started).TotalSeconds)
        } while (($status -eq "QUEUED" -or $status -eq "RUNNING") -and (Get-Date) -lt $deadline)

        if ($status -eq "SUCCEEDED") {
            $answer = $job.Body.result.answer
            Write-Result "the job succeeded" $true
            Write-Result "it returned a report with references" ($answer -match "## References") ($job.Body.result.stopReason)
            Write-Host ("        stop reason {0}, cost `${1:N2}, {2} characters" -f $job.Body.result.stopReason, $job.Body.estimatedCostUsd, $answer.Length)
            $fc = $job.Body.result.factCheck
            if ($fc) { Write-Host ("        fact-check: {0} claims checked, {1} issues" -f $fc.claims_checked, @($fc.issues).Count) }
        } elseif ($status -eq "FAILED") {
            Write-Result "the job succeeded" $false ("{0} (reference {1})" -f $job.Body.error.detail, $job.Body.error.errorId)
        } else {
            Write-Result "the job finished within $TimeoutMinutes minutes" $false "still $status; job id $id"
        }
    }
}

if ($script:failures) {
    Write-Host "$($script:failures) check(s) failed." -ForegroundColor Red
    exit 1
}
Write-Host "All checks passed." -ForegroundColor Green
