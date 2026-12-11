$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$temporary = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../work/tmp'))
New-Item -ItemType Directory -Path $temporary -Force | Out-Null
$env:JAVA_TOOL_OPTIONS = "-Djava.io.tmpdir=$temporary"
$env:SERVER_PORT = '8091'
$env:WEBAUTHN_ORIGIN = 'http://localhost:8091'
$jar = Join-Path $PSScriptRoot 'target/medipass-backend-0.1.0.jar'
$buildInputs = @((Get-Item -LiteralPath (Join-Path $PSScriptRoot 'pom.xml'))) +
    @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src') -Recurse -File)
$latestInput = ($buildInputs | Measure-Object -Property LastWriteTime -Maximum).Maximum
$needsBuild = -not (Test-Path -LiteralPath $jar)
if (-not $needsBuild) {
    $needsBuild = $latestInput -gt (Get-Item -LiteralPath $jar).LastWriteTime
}
if ($needsBuild) {
    if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) { throw 'Cần cài JDK 17+ và Maven để build backend.' }
    mvn package
}
java -jar $jar
