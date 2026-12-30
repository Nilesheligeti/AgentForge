# AgentForge Local Health Check
function Check-Http([string]$label, [string]$url) {
    try {
        $r = Invoke-WebRequest -Uri $url -TimeoutSec 5 -UseBasicParsing
        Write-Host ("[OK]   {0,-20} {1} (HTTP {2})" -f $label, $url, $r.StatusCode) -ForegroundColor Green
    } catch {
        Write-Host ("[FAIL] {0,-20} {1} ({2})" -f $label, $url, $_.Exception.Message) -ForegroundColor Red
    }
}

$pg = Get-NetTCPConnection -LocalPort 5432 -State Listen -ErrorAction SilentlyContinue
if ($pg) { Write-Host "[OK]   PostgreSQL 16       127.0.0.1:5432 (LISTENING)" -ForegroundColor Green }
else { Write-Host "[FAIL] PostgreSQL 16       127.0.0.1:5432 (NOT LISTENING)" -ForegroundColor Red }

Check-Http "Ollama"            "http://127.0.0.1:11434/api/version"
Check-Http "FastAPI AI Engine" "http://127.0.0.1:8000/health"
Check-Http "Spring Boot API"   "http://127.0.0.1:8080/api/health"
Check-Http "React Frontend"    "http://127.0.0.1:5173/"
