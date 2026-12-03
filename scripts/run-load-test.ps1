# Starts the shortener on a throwaway in-memory database, runs the Gatling simulation against it, and stops it again.
#   scripts\run-load-test.ps1
#   scripts\run-load-test.ps1 -DredirectRate=500 -DdurationSeconds=60
# Arguments are passed to Gatling as system properties. The exit code is Gatling's: non-zero when an assertion fails.
# Requires JDK 21 on PATH (or JAVA_HOME set to it).
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

& .\mvnw.cmd -B -ntp -q -DskipTests -pl shortener-service -am package
if ($LASTEXITCODE -ne 0) { exit 1 }

$bytes = New-Object byte[] 36
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$env:SHORTENER_JWT_SECRET = [Convert]::ToBase64String($bytes).Replace('+', 'a').Replace('/', 'b').Replace('=', 'c')
$env:SHORTENER_DB_URL = 'jdbc:h2:mem:load;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1'

New-Item -ItemType Directory -Force load-tests\target | Out-Null
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
$service = Start-Process -FilePath $java -ArgumentList '-Duser.timezone=UTC', '-jar', 'shortener-service\target\shortener-service-0.1.0-SNAPSHOT.jar' `
    -RedirectStandardOutput load-tests\target\shortener.log -RedirectStandardError load-tests\target\shortener.err -PassThru -WindowStyle Hidden
try {
    Write-Host "Waiting for the shortener (pid $($service.Id)) to be healthy..."
    $ready = $false
    for ($i = 0; $i -lt 90 -and -not $ready; $i++) {
        if ($service.HasExited) { throw 'The shortener exited; see load-tests\target\shortener.log' }
        try { $ready = (Invoke-WebRequest http://localhost:8081/actuator/health -UseBasicParsing -TimeoutSec 2).StatusCode -eq 200 } catch { Start-Sleep 1 }
    }
    if (-not $ready) { throw 'The shortener did not become healthy in time.' }

    # PowerShell would split -Dname=value at the '=', so each argument is quoted whole.
    # @() matters: with a single argument the pipeline yields a bare string, and splatting a string passes its characters one by one.
    $quoted = @($args | ForEach-Object { "`"$_`"" })
    & .\mvnw.cmd -B -ntp -Pload-tests -pl load-tests gatling:test @quoted
    exit $LASTEXITCODE
}
finally {
    Stop-Process -Id $service.Id -Force -ErrorAction SilentlyContinue
}
