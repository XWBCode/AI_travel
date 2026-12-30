# Local development launcher for one service (ai-travel).
# Usage (one target per terminal / background job):
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/start-local.ps1 python
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/start-local.ps1 java
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/start-local.ps1 frontend
#
# - Python loads root .env, then backend-ai/.env (weather creds + APP_ENV=dev).
# - Java loads root .env, then backend-ai/.env (for WEATHER_PROVIDER=qweather;
#   Spring Boot does not read .env files on its own).
# - Secrets are never printed. Stop a service with Ctrl+C in its own terminal.
param(
    [Parameter(Position = 0)]
    [ValidateSet('python', 'java', 'frontend')]
    [string]$Target = 'python'
)

$ErrorActionPreference = 'Continue'
$Root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path

function Import-DotEnv {
    param([Parameter(Mandatory = $true)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { throw "env file not found: $Path" }
    $raw = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $Path).Path, [System.Text.Encoding]::UTF8)
    $raw = $raw.TrimStart([char]0xFEFF)
    foreach ($line in [regex]::Split($raw, '\r\n|\n|\r')) {
        if ($line -match '^\s*#') { continue }
        if ($line -notmatch '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') { continue }
        $name = $Matches[1].Trim()
        $value = $Matches[2]
        if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        [Environment]::SetEnvironmentVariable($name, $value, 'Process')
    }
}

if ($Target -eq 'python') {
    Import-DotEnv (Join-Path $Root '.env')
    Import-DotEnv (Join-Path $Root 'backend-ai\.env')
    Set-Location (Join-Path $Root 'backend-ai')
    & '.\.venv\Scripts\python.exe' -m uvicorn app.main:app --host 127.0.0.1 --port 8000
    exit $LASTEXITCODE
}

if ($Target -eq 'java') {
    Import-DotEnv (Join-Path $Root '.env')
    Import-DotEnv (Join-Path $Root 'backend-ai\.env')
    Set-Location (Join-Path $Root 'backend-java')
    & 'mvn.cmd' -o spring-boot:run -q
    exit $LASTEXITCODE
}

Set-Location (Join-Path $Root 'frontend')
& 'npm.cmd' run dev
exit $LASTEXITCODE
