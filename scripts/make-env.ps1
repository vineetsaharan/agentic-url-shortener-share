# Creates .env for compose.yaml with random secrets. It never overwrites an existing .env, and it prints no secret.
# Run from anywhere: powershell -File scripts\make-env.ps1
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

if (Test-Path .env) {
    Write-Error ".env already exists; leaving it alone. Delete it first if you want new secrets."
    exit 1
}

# Cryptographically random letters and digits.
function New-Secret([int]$length) {
    $alphabet = [char[]]'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'
    $bytes = New-Object byte[] ($length * 4)
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $chars = for ($i = 0; $i -lt $length; $i++) { $alphabet[[BitConverter]::ToUInt32($bytes, $i * 4) % $alphabet.Length] }
    -join $chars
}

$lines = @(
    "POSTGRES_PASSWORD=$(New-Secret 32)",
    "SHORTENER_JWT_SECRET=$(New-Secret 48)",
    "ORCHESTRATOR_TOKEN_ALICE=$(New-Secret 32)",
    "ORCHESTRATOR_TOKEN_BOB=$(New-Secret 32)",
    "GRAFANA_ADMIN_PASSWORD=$(New-Secret 24)"
)
# UTF-8 without a byte-order mark: compose reads the first variable name from the start of the file.
[System.IO.File]::WriteAllLines((Join-Path (Get-Location) '.env'), $lines, (New-Object System.Text.UTF8Encoding($false)))

Write-Host "Created .env with random secrets (it is ignored by Git). Start the stack with: docker compose up --build"
Write-Host "Your reviewer tokens, for signing in to http://localhost:8090, are the two ORCHESTRATOR_TOKEN_* lines in .env."
