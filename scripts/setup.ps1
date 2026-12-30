# AgentForge Windows Dev Setup Script (user-space, no admin required)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

Write-Host "=== AgentForge Setup Check ===" -ForegroundColor Cyan
$nodeDir = Join-Path $env:LOCALAPPDATA 'AgentForge\runtimes\nodejs'
$pgBin = Join-Path $env:LOCALAPPDATA 'AgentForge\runtimes\pgsql\bin'
if (Test-Path $nodeDir) { $env:PATH = "$nodeDir;$env:PATH" }
if (Test-Path $pgBin) { $env:PATH = "$pgBin;$env:PATH" }

foreach ($cmd in 'java','mvn','python','node','npm','postgres','psql','ollama') {
    $found = Get-Command $cmd -ErrorAction SilentlyContinue
    if ($found) { Write-Host "  [OK] $cmd -> $($found.Source)" -ForegroundColor Green }
    else { Write-Host "  [MISSING] $cmd" -ForegroundColor Yellow }
}

if (-not (Test-Path '.env')) {
    function New-RandomBase64([int]$bytes) {
        $buf = New-Object byte[] $bytes
        [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($buf)
        return [Convert]::ToBase64String($buf)
    }
    function New-RandomHex([int]$bytes) {
        $buf = New-Object byte[] $bytes
        [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($buf)
        return ($buf | ForEach-Object { $_.ToString('x2') }) -join ''
    }
    $pgPass = New-RandomHex 18
    $jwt = New-RandomHex 32
    $enc = New-RandomBase64 32
    $tok = New-RandomHex 32
    @"
APP_ENV=development
POSTGRES_DB=agentforge
POSTGRES_USER=agentforge
POSTGRES_PASSWORD=$pgPass
POSTGRES_PORT=5432
BACKEND_PORT=8080
SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/agentforge
SPRING_DATASOURCE_USERNAME=agentforge
SPRING_DATASOURCE_PASSWORD=$pgPass
JWT_SECRET=$jwt
JWT_ACCESS_TOKEN_TTL_SECONDS=900
REFRESH_TOKEN_TTL_DAYS=7
APP_ENCRYPTION_KEY=$enc
AUTH_RATE_LIMIT_PER_MINUTE=30
CORS_ALLOWED_ORIGINS=http://localhost:5173,http://127.0.0.1:5173
REDIS_ENABLED=false
SPRING_DATA_REDIS_URL=redis://127.0.0.1:6379/0
AI_ENGINE_BASE_URL=http://127.0.0.1:8000
AI_ENGINE_INTERNAL_TOKEN=$tok
INTERNAL_API_TOKEN=$tok
BACKEND_BASE_URL=http://127.0.0.1:8080
CHECKPOINT_DIR=./data/checkpoints
DATABASE_URL=postgresql+psycopg://agentforge:$pgPass@127.0.0.1:5432/agentforge
REDIS_URL=redis://127.0.0.1:6379/0
OLLAMA_BASE_URL=http://127.0.0.1:11434
OLLAMA_MODEL=qwen2.5:3b
GEMINI_API_KEY=
OPENAI_API_KEY=
"@ | Set-Content -Path '.env' -Encoding UTF8 -NoNewline
    Write-Host "  [OK] Generated .env with secure local secrets (values hidden)." -ForegroundColor Green
} else {
    Write-Host "  [OK] Existing .env preserved." -ForegroundColor Green
}

Write-Host "Run .\scripts\start-dev.ps1 to start the full stack." -ForegroundColor Cyan
