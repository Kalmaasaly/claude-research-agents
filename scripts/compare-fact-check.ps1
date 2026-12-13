<#
.SYNOPSIS
  Measures report quality with and without the fact-check agent.

.DESCRIPTION
  For each question, runs a thorough (refine) report twice, with "factCheck": true and false, and compares the
  evaluator's final score, the number of passes, the fact-check findings, the time and the cost. Results are
  printed and saved to a CSV file.

  This spends Anthropic credits: each refine run costs up to research.refinement.max-total-usd ($3.50 by
  default), usually about $0.50-$1.50. With the 3 default questions that is 6 runs, roughly $3-$9.

  The caller's limits apply: by default 2 jobs at once and a $5.00 daily budget, and a refine job reserves $3.50.
  Raise the caller's daily budget first, for example:
    PATCH /admin/v1/clients/<id>  {"dailyBudgetUsd": 20, "maxConcurrent": 2}

.EXAMPLE
  .\scripts\compare-fact-check.ps1 -BaseUrl http://localhost:8080 -ApiKey rd_...
.EXAMPLE
  .\scripts\compare-fact-check.ps1 -ApiKey rd_... -QuestionsFile my-questions.txt -Yes
#>
param(
    [string] $BaseUrl = "http://localhost:8080",
    [string] $ApiKey = "",
    [string] $QuestionsFile = "",
    [string] $OutFile = "fact-check-comparison.csv",
    [int] $TimeoutMinutes = 20,
    [switch] $Yes
)

$ErrorActionPreference = "Stop"
$BaseUrl = $BaseUrl.TrimEnd("/")

$questions = @(
    "What does the evidence say about the impact of AI coding assistants on developer productivity and code quality?",
    "Compare solid-state and sodium-ion batteries for electric vehicles: cost, safety and range.",
    "How effective are four-day work weeks, according to trials run since 2019?"
)
if ($QuestionsFile) {
    # [string] drops the extra properties Get-Content adds, which ConvertTo-Json would otherwise send
    $questions = @(Get-Content -Path $QuestionsFile -Encoding UTF8 | ForEach-Object { ([string] $_).Trim() } |
        Where-Object { $_ -ne "" })
}

$runs = $questions.Count * 2
Write-Host "This runs $runs thorough reports ($($questions.Count) questions, with and without fact-check)." -ForegroundColor Cyan
Write-Host ("Expected cost: roughly `${0:N0}-`${1:N0} of Anthropic credits (at most `${2:N2})." -f ($runs * 0.5), ($runs * 1.5), ($runs * 3.5)) -ForegroundColor Cyan
if (-not $Yes) {
    $answer = Read-Host "Continue? (y/n)"
    if ($answer -notmatch "^(y|yes)$") { Write-Host "Stopped; nothing was spent."; exit 0 }
}

$headers = @{}
if ($ApiKey) { $headers = @{ Authorization = "Bearer $ApiKey" } }

function Invoke-Json([string] $method, [string] $path, $body = $null) {
    $params = @{ Method = $method; Uri = "$BaseUrl$path"; Headers = $headers }
    if ($null -ne $body) {
        $params.Body = [System.Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Compress))
        $params.ContentType = "application/json; charset=utf-8"
    }
    return Invoke-RestMethod @params
}

# Submits a refine job; returns its id, or the reason it was refused.
function Submit-Refine([string] $question, [bool] $factCheck) {
    try {
        $job = Invoke-Json POST "/api/v1/jobs/research/refine" @{ question = [string] $question; factCheck = $factCheck }
        return @{ Id = $job.id; Error = $null }
    } catch {
        $detail = $_.ErrorDetails.Message
        try { $detail = ($detail | ConvertFrom-Json).detail } catch { }
        if (-not $detail) { $detail = $_.Exception.Message }
        return @{ Id = $null; Error = "refused: $detail" }
    }
}

function Wait-Job([string] $id) {
    $deadline = (Get-Date).AddMinutes($TimeoutMinutes)
    do {
        Start-Sleep -Seconds 10
        $job = Invoke-Json GET "/api/v1/jobs/$id"
    } while (($job.status -eq "QUEUED" -or $job.status -eq "RUNNING") -and (Get-Date) -lt $deadline)
    return $job
}

function Get-Row([string] $question, [bool] $factCheck, $job) {
    $row = [ordered] @{
        question       = $question
        factCheck      = $factCheck
        status         = $job.status
        finalScore     = ""
        scores         = ""
        passes         = ""
        stopReason     = ""
        claimsChecked  = ""
        issuesFound    = ""
        issuesFixed    = ""
        minutes        = ""
        costUsd        = ""
        error          = ""
    }
    if ($job.startedAt -and $job.finishedAt) {
        $row.minutes = "{0:N1}" -f (([datetime] $job.finishedAt) - ([datetime] $job.startedAt)).TotalMinutes
    }
    if ($job.status -eq "SUCCEEDED") {
        $result = $job.result
        $scores = @($result.scores)
        $row.scores = ($scores -join " > ")
        if ($scores.Count -gt 0) { $row.finalScore = ($scores | Measure-Object -Maximum).Maximum }
        $row.passes = @($result.passes).Count
        $row.stopReason = $result.stopReason
        $row.costUsd = "{0:N2}" -f $job.estimatedCostUsd
        $best = @($result.passes) | Where-Object { $_.number -eq $result.bestPass } | Select-Object -First 1
        $fc = if ($best) { $best.run.factCheck } else { $null }
        if ($fc) {
            $row.claimsChecked = $fc.claims_checked
            $row.issuesFound = @($fc.issues).Count
            $row.issuesFixed = if ($fc.corrected) { @($fc.issues).Count } else { 0 }
        }
    } elseif ($job.error) {
        $row.error = "{0} (reference {1})" -f $job.error.detail, $job.error.errorId
    }
    return [pscustomobject] $row
}

$rows = @()
$i = 0
foreach ($question in $questions) {
    $i++
    Write-Host "[$i/$($questions.Count)] $question" -ForegroundColor Cyan
    # The two variants run at the same time (a caller may run 2 jobs at once by default).
    $with = Submit-Refine $question $true
    $without = Submit-Refine $question $false
    foreach ($variant in @(@{ FactCheck = $true; Job = $with }, @{ FactCheck = $false; Job = $without })) {
        if ($variant.Job.Id) {
            $rows += Get-Row $question $variant.FactCheck (Wait-Job $variant.Job.Id)
        } else {
            $rows += Get-Row $question $variant.FactCheck ([pscustomobject] @{ status = "REFUSED";
                error = [pscustomobject] @{ detail = $variant.Job.Error; errorId = "-" } })
        }
    }
    $rows | Select-Object -Last 2 | Format-Table factCheck, status, finalScore, scores, passes, issuesFound, minutes, costUsd -AutoSize | Out-Host
}

$rows | Export-Csv -Path $OutFile -NoTypeInformation -Encoding UTF8
Write-Host "Saved to $OutFile" -ForegroundColor Green

$ok = $rows | Where-Object { $_.status -eq "SUCCEEDED" -and $_.finalScore -ne "" }
foreach ($variant in @($true, $false)) {
    $set = @($ok | Where-Object { $_.factCheck -eq $variant })
    if ($set.Count -eq 0) { continue }
    $score = ($set | Measure-Object -Property finalScore -Average).Average
    $cost = ($set | ForEach-Object { [double] $_.costUsd } | Measure-Object -Average).Average
    Write-Host ("factCheck={0}: {1} runs, average final score {2:N1}/10, average cost `${3:N2}" -f $variant, $set.Count, $score, $cost)
}
