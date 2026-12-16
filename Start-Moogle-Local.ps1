$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$project = Join-Path $root 'HW8_Group11/moogle'
if (!(Test-Path -LiteralPath (Join-Path $project 'pom.xml'))) { throw 'Project not found.' }
# Keep credentials in process environment only, never in this script or Git.
if ([string]::IsNullOrWhiteSpace($env:TAVILY_API_KEY)) {
    $secret = Read-Host 'Tavily API key' -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try { $env:TAVILY_API_KEY = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr); $secret.Dispose() }
}
if ([string]::IsNullOrWhiteSpace($env:TAVILY_API_KEY)) { throw 'Tavily key missing.' }
$env:TAVILY_ENABLED = 'true'
$env:MOOGLE_AI_ENABLED = 'true'
$env:MOOGLE_AI_MODEL = 'qwen2.5:3b'
$env:MOOGLE_AI_TIMEOUT_MS = '90000'
$env:SERVER_ADDRESS = '127.0.0.1'
try {
    $body = @{ model = $env:MOOGLE_AI_MODEL; prompt = ''; stream = $false; keep_alive = '20m' } | ConvertTo-Json -Compress
    Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/generate' -Method Post -ContentType 'application/json' -Body $body -TimeoutSec 90 | Out-Null
    Write-Host 'Local model warmed up.'
} catch {
    Write-Warning 'Ollama warm-up failed. Starting ordinary search with AI disabled. Start Ollama and rerun this script to enable AI.'
    $env:MOOGLE_AI_ENABLED = 'false'
}
Write-Host 'Open http://localhost:8080/?ranked=1&version=1.2 after Spring Boot starts.'
Push-Location -LiteralPath $project
try { & .\mvnw.cmd spring-boot:run; if ($LASTEXITCODE -ne 0) { throw 'Spring Boot exited with an error.' } }
finally { Pop-Location }
