param(
    [switch]$StopDocker
)

$ErrorActionPreference = 'Continue'

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$DeployDir = Join-Path $RepoRoot 'deploy'
$LogsDir = Join-Path $RepoRoot 'logs'
$PidFile = Join-Path $LogsDir '.backend-pids.json'

function Stop-ProcessTree([int]$pidToStop, [string]$label) {
    $proc = Get-Process -Id $pidToStop -ErrorAction SilentlyContinue
    if ($null -eq $proc) {
        Write-Host "  [SKIP] $label (PID=$pidToStop) is not running" -ForegroundColor DarkGray
        return
    }
    try {
        & taskkill /PID $pidToStop /T /F | Out-Null
        Write-Host "  [STOPPED] $label (PID=$pidToStop)" -ForegroundColor Green
    } catch {
        Stop-Process -Id $pidToStop -Force -ErrorAction SilentlyContinue
        Write-Host "  [STOPPED] $label (PID=$pidToStop)" -ForegroundColor Green
    }
}

Write-Host '==> Stopping SMLOS local application processes' -ForegroundColor Cyan

if (Test-Path $PidFile) {
    try {
        $pids = Get-Content $PidFile -Raw | ConvertFrom-Json
        foreach ($prop in $pids.PSObject.Properties) {
            if ($prop.Value) {
                Stop-ProcessTree -pidToStop ([int]$prop.Value) -label $prop.Name
            }
        }
    } catch {
        Write-Host "  [WARN] Could not parse $PidFile" -ForegroundColor Yellow
    }
    Remove-Item $PidFile -Force -ErrorAction SilentlyContinue
} else {
    Write-Host '  No PID file found. Checking common backend ports (8080, 8000)...' -ForegroundColor DarkGray
    foreach ($port in @(8080, 8000)) {
        $conns = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
        foreach ($c in $conns) {
            if ($c.OwningProcess -gt 0) {
                Stop-ProcessTree -pidToStop $c.OwningProcess -label "Port $port"
            }
        }
    }
}

if ($StopDocker) {
    Write-Host "`n==> Stopping Docker infrastructure containers" -ForegroundColor Cyan
    Push-Location $DeployDir
    try {
        docker compose down
    } finally {
        Pop-Location
    }
}

Write-Host "`n[DONE] SMLOS services stopped." -ForegroundColor Green
