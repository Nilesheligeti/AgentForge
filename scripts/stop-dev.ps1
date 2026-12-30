# Stop AgentForge processes started by start-dev.ps1 (leaves external Ollama alone)
$pidDir = Join-Path $env:LOCALAPPDATA 'AgentForge\pids'
if (-not (Test-Path $pidDir)) {
    Write-Host "No PID directory found at $pidDir."
    exit 0
}
foreach ($name in 'frontend','backend','ai-engine','postgres') {
    $pidFile = Join-Path $pidDir "$name.pid"
    if (Test-Path $pidFile) {
        $procId = (Get-Content $pidFile -ErrorAction SilentlyContinue).Trim()
        if ($procId -match '^\d+$') {
            $proc = Get-Process -Id ([int]$procId) -ErrorAction SilentlyContinue
            if ($proc) {
                Write-Host "Stopping $name (PID $procId) ..."
                Stop-Process -Id ([int]$procId) -Force -ErrorAction SilentlyContinue
            }
        }
        Remove-Item -Force $pidFile -ErrorAction SilentlyContinue
    }
}
Write-Host "Done."
