param(
    [switch]$SkipDocker,
    [switch]$SkipPython,
    [switch]$SkipWorker,
    [switch]$Rebuild,
    [switch]$NewWindows,
    [switch]$WithFrontend,
    [switch]$KeepAlive
)

$ErrorActionPreference = 'Stop'

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$DeployDir = Join-Path $RepoRoot 'deploy'
$JavaDir = Join-Path $RepoRoot 'backend\core-java'
$PythonDir = Join-Path $RepoRoot 'backend\ai-python'
$FrontendDir = Join-Path $RepoRoot 'frontend'
$LogsDir = Join-Path $RepoRoot 'logs'
$PidFile = Join-Path $LogsDir '.backend-pids.json'

if (-not (Test-Path $LogsDir)) {
    New-Item -ItemType Directory -Path $LogsDir -Force | Out-Null
}

function Write-Step([string]$msg) {
    Write-Host "`n==> $msg" -ForegroundColor Cyan
}

function Write-Ok([string]$msg) {
    Write-Host "  [OK] $msg" -ForegroundColor Green
}

function Write-WarnLine([string]$msg) {
    Write-Host "  [WARN] $msg" -ForegroundColor Yellow
}

function Test-PortInUse([int]$port) {
    try {
        $conn = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
        return ($null -ne $conn)
    } catch {
        return $false
    }
}

function Resolve-Jdk21Home {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        $prevPref = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            $verOut = & cmd.exe /c "`"$(Join-Path $env:JAVA_HOME 'bin\java.exe')`" -version 2>&1" | Out-String
        } finally {
            $ErrorActionPreference = $prevPref
        }
        if ($verOut -match '"21\.') {
            return $env:JAVA_HOME
        }
    }
    $candidates = @()
    if (Test-Path 'C:\Program Files\Java') {
        $candidates += Get-ChildItem -Path 'C:\Program Files\Java' -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending |
            Select-Object -ExpandProperty FullName
    }
    foreach ($dir in $candidates) {
        if (Test-Path (Join-Path $dir 'bin\java.exe')) {
            return $dir
        }
    }
    throw 'JDK 21 not found. Please install JDK 21 or set JAVA_HOME to your JDK 21 directory.'
}

function Load-DotEnv([string]$envPath) {
    if (-not (Test-Path $envPath)) {
        return
    }
    foreach ($line in Get-Content $envPath) {
        $trimmed = $line.Trim()
        if ($trimmed.Length -eq 0 -or $trimmed.StartsWith('#')) {
            continue
        }
        $eqIdx = $trimmed.IndexOf('=')
        if ($eqIdx -le 0) {
            continue
        }
        $key = $trimmed.Substring(0, $eqIdx).Trim()
        $val = $trimmed.Substring($eqIdx + 1).Trim()
        if (($val.StartsWith('"') -and $val.EndsWith('"')) -or ($val.StartsWith("'") -and $val.EndsWith("'"))) {
            $val = $val.Substring(1, $val.Length - 2)
        }
        if ($key -and -not [Environment]::GetEnvironmentVariable($key, 'Process')) {
            [Environment]::SetEnvironmentVariable($key, $val, 'Process')
        }
    }
}

function Wait-HttpOk([string]$url, [int]$timeoutSec = 45) {
    for ($i = 0; $i -lt $timeoutSec; $i++) {
        try {
            $resp = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 3
            if ($resp.StatusCode -ge 200 -and $resp.StatusCode -lt 300) {
                return $true
            }
        } catch {}
        Start-Sleep -Seconds 1
    }
    return $false
}

# 1. Load deploy/.env
$envFile = Join-Path $DeployDir '.env'
$envExample = Join-Path $DeployDir '.env.example'
if (-not (Test-Path $envFile) -and (Test-Path $envExample)) {
    Copy-Item $envExample $envFile
    Write-Ok "Created deploy/.env from .env.example"
}
Load-DotEnv $envFile

# 2. Start Docker infrastructure
if (-not $SkipDocker) {
    Write-Step 'Checking and starting Docker infrastructure (MySQL, Valkey, Qdrant, MinIO, LiteLLM)'
    Push-Location $DeployDir
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        docker compose up -d
        $dockerExit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPref
        Pop-Location
    }
    if ($dockerExit -ne 0) {
        throw 'docker compose up -d failed. Ensure Docker Desktop is running.'
    }
    Write-Ok 'Docker infrastructure containers are up'
} else {
    Write-WarnLine 'Skipping Docker infrastructure check (-SkipDocker)'
}

# 3. Locate JDK 21 and build core-java JAR if needed
Write-Step 'Preparing Java Core Backend (JDK 21)'
$jdk21Home = Resolve-Jdk21Home
$env:JAVA_HOME = $jdk21Home
$env:Path = "$jdk21Home\bin;$env:Path"
Write-Ok "Using JAVA_HOME=$jdk21Home"

$jarPath = Join-Path $JavaDir 'target\smlos-core-java-0.1.0-SNAPSHOT.jar'
$needsBuild = $Rebuild -or (-not (Test-Path $jarPath))
if (-not $needsBuild) {
    $jarTime = (Get-Item $jarPath).LastWriteTimeUtc
    $newerSrc = Get-ChildItem -Path (Join-Path $JavaDir 'src\main') -Recurse -File |
        Where-Object { $_.LastWriteTimeUtc -gt $jarTime } |
        Select-Object -First 1
    if ($null -ne $newerSrc) {
        $needsBuild = $true
        Write-Host "  Detected newer source file ($($newerSrc.Name)); rebuilding JAR..." -ForegroundColor DarkGray
    }
}

if ($needsBuild) {
    Push-Location $JavaDir
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        mvn package -DskipTests
        $mvnExit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPref
        Pop-Location
    }
    if ($mvnExit -ne 0) {
        throw 'Maven package failed for backend/core-java'
    }
    Write-Ok 'Built smlos-core-java executable JAR'
} else {
    Write-Ok 'Existing core-java JAR is up to date (use -Rebuild to force rebuild)'
}

# 4. Track started processes
$pids = [ordered]@{}
if (Test-Path $PidFile) {
    try {
        $existing = Get-Content $PidFile -Raw | ConvertFrom-Json
        foreach ($prop in $existing.PSObject.Properties) {
            $pids[$prop.Name] = $prop.Value
        }
    } catch {}
}

# 5. Start core-java (:8080)
Write-Step 'Starting Java Core Backend (:8080)'
if (Test-PortInUse 8080) {
    Write-WarnLine 'Port 8080 is already listening. Skipping core-java launch (run stop-backend.ps1 first to restart).'
} else {
    $javaExe = Join-Path $jdk21Home 'bin\java.exe'
    if ($NewWindows) {
        $cmd = "Set-Location '$JavaDir'; `$env:JAVA_HOME='$jdk21Home'; & '$javaExe' -jar '$jarPath'"
        $p = Start-Process powershell -ArgumentList '-NoExit', '-Command', $cmd -PassThru
        $pids['coreJava'] = $p.Id
    } else {
        $outLog = Join-Path $LogsDir 'core-java.out.log'
        $errLog = Join-Path $LogsDir 'core-java.err.log'
        $p = Start-Process -FilePath $javaExe -ArgumentList '-jar', $jarPath -WorkingDirectory $JavaDir `
            -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
        $pids['coreJava'] = $p.Id
    }
    Write-Host '  Waiting for http://localhost:8080/api/v1/system/meta ...' -ForegroundColor DarkGray
    if (Wait-HttpOk 'http://127.0.0.1:8080/api/v1/system/meta' 45) {
        Write-Ok "Java Core is UP on http://localhost:8080 (PID=$($pids['coreJava']))"
    } else {
        Write-WarnLine 'Java Core did not respond within 45s. Check logs\core-java.out.log and logs\core-java.err.log'
    }
}

# 6. Start ai-python FastAPI (:8000) and Taskiq Worker
$venvPython = Join-Path $PythonDir '.venv\Scripts\python.exe'
$venvTaskiq = Join-Path $PythonDir '.venv\Scripts\taskiq.exe'

if (-not $SkipPython) {
    Write-Step 'Starting Python AI Service (:8000)'
    if (-not (Test-Path $venvPython)) {
        Write-WarnLine "Python venv not found at $venvPython. Run 'cd backend\ai-python; uv sync --python 3.12 --extra dev' first."
    } elseif (Test-PortInUse 8000) {
        Write-WarnLine 'Port 8000 is already listening. Skipping ai-python launch.'
    } else {
        if ($NewWindows) {
            $cmd = "Set-Location '$PythonDir'; & '$venvPython' -m uvicorn app.main:app --host 0.0.0.0 --port 8000"
            $p = Start-Process powershell -ArgumentList '-NoExit', '-Command', $cmd -PassThru
            $pids['aiPython'] = $p.Id
        } else {
            $outLog = Join-Path $LogsDir 'ai-python.out.log'
            $errLog = Join-Path $LogsDir 'ai-python.err.log'
            $p = Start-Process -FilePath $venvPython -ArgumentList '-m', 'uvicorn', 'app.main:app', '--host', '0.0.0.0', '--port', '8000' `
                -WorkingDirectory $PythonDir -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
            $pids['aiPython'] = $p.Id
        }
        if (Wait-HttpOk 'http://127.0.0.1:8000/health' 25) {
            Write-Ok "Python AI Service is UP on http://localhost:8000 (PID=$($pids['aiPython']))"
        } else {
            Write-WarnLine 'Python AI Service did not respond within 25s. Check logs\ai-python.err.log'
        }
    }

    if (-not $SkipWorker -and (Test-Path $venvTaskiq)) {
        Write-Step 'Starting Python Taskiq Worker'
        $workerRunning = $false
        if ($pids.Contains('taskiqWorker') -and $pids['taskiqWorker']) {
            $existingWorker = Get-Process -Id ([int]$pids['taskiqWorker']) -ErrorAction SilentlyContinue
            if ($null -ne $existingWorker) {
                $workerRunning = $true
            }
        }
        if ($workerRunning) {
            Write-WarnLine "Taskiq Worker already running (PID=$($pids['taskiqWorker']))."
        } else {
            if ($NewWindows) {
                $cmd = "Set-Location '$PythonDir'; & '$venvTaskiq' worker app.worker.broker:broker app.worker.tasks --workers 1"
                $p = Start-Process powershell -ArgumentList '-NoExit', '-Command', $cmd -PassThru
                $pids['taskiqWorker'] = $p.Id
            } else {
                $outLog = Join-Path $LogsDir 'taskiq-worker.out.log'
                $errLog = Join-Path $LogsDir 'taskiq-worker.err.log'
                $p = Start-Process -FilePath $venvTaskiq -ArgumentList 'worker', 'app.worker.broker:broker', 'app.worker.tasks', '--workers', '1' `
                    -WorkingDirectory $PythonDir -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
                $pids['taskiqWorker'] = $p.Id
            }
            Write-Ok "Taskiq Worker launched (PID=$($pids['taskiqWorker']))"
        }
    }
}

# 7. Optional Frontend Dev Server (:5173)
if ($WithFrontend) {
    Write-Step 'Starting Frontend Vite Dev Server (:5173)'
    if (Test-PortInUse 5173) {
        Write-WarnLine 'Port 5173 is already listening. Skipping frontend launch.'
    } else {
        if ($NewWindows) {
            $cmd = "Set-Location '$FrontendDir'; npm run dev"
            $p = Start-Process powershell -ArgumentList '-NoExit', '-Command', $cmd -PassThru
            $pids['frontend'] = $p.Id
        } else {
            $outLog = Join-Path $LogsDir 'frontend.out.log'
            $errLog = Join-Path $LogsDir 'frontend.err.log'
            $p = Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', 'npm run dev' -WorkingDirectory $FrontendDir `
                -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
            $pids['frontend'] = $p.Id
        }
        if (Wait-HttpOk 'http://127.0.0.1:5173' 20) {
            Write-Ok "Frontend is UP on http://localhost:5173 (PID=$($pids['frontend']))"
        } else {
            Write-WarnLine 'Frontend did not respond within 20s. Check logs\frontend.out.log'
        }
    }
}

# Save PID file
$pids | ConvertTo-Json | Set-Content -Path $PidFile -Encoding UTF8

# 8. Print final live summary
Write-Host "`n============================================================" -ForegroundColor Green
Write-Host ' SMLOS Backend Stack Ready for Live Testing' -ForegroundColor Green
Write-Host '============================================================' -ForegroundColor Green
Write-Host '  Java Core API  : http://localhost:8080/api/health'
Write-Host '  Python AI API  : http://localhost:8000/health'
Write-Host '  LiteLLM Proxy  : http://localhost:4000/health/liveliness'
Write-Host '  MinIO Console  : http://localhost:9001  (smlosadmin / smlos_minio_dev_2026)'
Write-Host '  Default Admin  : admin / Admin@2026'
if ($WithFrontend) {
    Write-Host '  Frontend UI    : http://localhost:5173'
} else {
    Write-Host '  Start Frontend : cd frontend; npm run dev   (or rerun with -WithFrontend)'
}
Write-Host '  Logs Directory : logs\'
Write-Host '  Stop Command   : .\scripts\stop-backend.ps1'
Write-Host '============================================================' -ForegroundColor Green

if ($KeepAlive -and $pids.Contains('coreJava') -and $pids['coreJava']) {
    Write-Host "KeepAlive active: watching core-java PID=$($pids['coreJava'])..." -ForegroundColor DarkGray
    Wait-Process -Id ([int]$pids['coreJava']) -ErrorAction SilentlyContinue
}
