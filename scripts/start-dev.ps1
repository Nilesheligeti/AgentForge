# Start full AgentForge local development stack (PostgreSQL, FastAPI, Spring Boot, React)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$pidDir = Join-Path $env:LOCALAPPDATA 'AgentForge\pids'
New-Item -ItemType Directory -Force -Path $pidDir | Out-Null

if (-not (Test-Path '.env')) { throw "Missing .env. Run .\scripts\setup.ps1 first." }

function Test-Port([int]$port) {
    return $null -ne (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue)
}

$nodeDir = Join-Path $env:LOCALAPPDATA 'AgentForge\runtimes\nodejs'
$pgBin = Join-Path $env:LOCALAPPDATA 'AgentForge\runtimes\pgsql\bin'
$pgData = Join-Path $env:LOCALAPPDATA 'AgentForge\postgres-data'
if (Test-Path $nodeDir) { $env:PATH = "$nodeDir;$env:PATH" }
if (Test-Path $pgBin) { $env:PATH = "$pgBin;$env:PATH" }

# Load .env into current session without printing secret values
foreach ($line in Get-Content -Path '.env') {
    $t = $line.Trim()
    if (-not $t -or $t.StartsWith('#')) { continue }
    $idx = $t.IndexOf('=')
    if ($idx -gt 0) { Set-Item -Path "Env:$($t.Substring(0, $idx))" -Value $t.Substring($idx + 1) }
}

if (-not (Test-Port 5432)) {
    Write-Host "Starting PostgreSQL 16 on 127.0.0.1:5432 ..."
    $p = Start-Process -FilePath (Join-Path $pgBin 'postgres.exe') -ArgumentList "-D `"$pgData`"" -PassThru -WindowStyle Hidden
    $p.Id | Set-Content (Join-Path $pidDir 'postgres.pid')
    Start-Sleep -Seconds 2
} else { Write-Host "PostgreSQL already listening on :5432." }

if (-not (Test-Port 8000)) {
    Write-Host "Starting FastAPI AI Engine on 127.0.0.1:8000 ..."
    $py = Join-Path $root 'ai-engine\.venv\Scripts\python.exe'
    $p = Start-Process -FilePath $py -ArgumentList '-m uvicorn app.main:app --host 127.0.0.1 --port 8000' -WorkingDirectory (Join-Path $root 'ai-engine') -PassThru -WindowStyle Hidden
    $p.Id | Set-Content (Join-Path $pidDir 'ai-engine.pid')
} else { Write-Host "FastAPI AI Engine already listening on :8000." }

if (-not (Test-Port 8080)) {
    Write-Host "Starting Spring Boot Backend on 127.0.0.1:8080 ..."
    $p = Start-Process -FilePath 'cmd.exe' -ArgumentList '/c mvn -q spring-boot:run' -WorkingDirectory (Join-Path $root 'backend') -PassThru -WindowStyle Hidden
    $p.Id | Set-Content (Join-Path $pidDir 'backend.pid')
} else { Write-Host "Spring Boot Backend already listening on :8080." }

if (-not (Test-Port 5173)) {
    Write-Host "Starting React Frontend on 127.0.0.1:5173 ..."
    $npm = Join-Path $nodeDir 'npm.cmd'
    if (-not (Test-Path $npm)) { $npm = 'npm.cmd' }
    $p = Start-Process -FilePath 'cmd.exe' -ArgumentList "/c `"$npm`" run dev -- --host 127.0.0.1 --port 5173" -WorkingDirectory (Join-Path $root 'frontend') -PassThru -WindowStyle Hidden
    $p.Id | Set-Content (Join-Path $pidDir 'frontend.pid')
} else { Write-Host "React Frontend already listening on :5173." }

Write-Host "Waiting for health checks..." -ForegroundColor Cyan
Start-Sleep -Seconds 5
& (Join-Path $PSScriptRoot 'health-check.ps1')
