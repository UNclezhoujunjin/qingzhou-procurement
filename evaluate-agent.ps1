param(
    [string]$Model = 'deepseek-flash',
    [string]$Endpoint = 'https://api.deepseek.com/chat/completions'
)
$ErrorActionPreference = 'Stop'
$names = @('QINGZHOU_AI_ENDPOINT','QINGZHOU_AI_MODEL','QINGZHOU_AI_LIVE_EVAL','QINGZHOU_AI_API_KEY')
$saved = @{}
foreach ($name in $names) { $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
Push-Location $PSScriptRoot
try {
    $env:QINGZHOU_AI_ENDPOINT = $Endpoint
    $env:QINGZHOU_AI_MODEL = $Model
    $env:QINGZHOU_AI_LIVE_EVAL = '1'
    $env:QINGZHOU_AI_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'Model API Key' -AsSecureString)).Password
    if ([string]::IsNullOrWhiteSpace($env:QINGZHOU_AI_API_KEY)) { throw 'API Key is required.' }
    & mvn.cmd -B -o -f backend/pom.xml -s backend/settings.xml -gs backend/settings.xml "-Dmaven.repo.local=$PWD/.cache/m2" "-DTEST_DB_URL=jdbc:h2:mem:agent-evaluation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" "-Dtest=UsabilityPolishTest#liveInventoryAgentEvaluation+liveKnowledgeEvaluation" test
    if ($LASTEXITCODE -ne 0) { throw 'Evaluation reported failures. Review the AI evaluation summary above.' }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
    Pop-Location
}
