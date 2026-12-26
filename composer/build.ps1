param([string]$Jdk)
$ErrorActionPreference = 'Stop'
if ($Jdk) { $env:JAVA_HOME = $Jdk }
$root = Split-Path -Parent $PSScriptRoot
Push-Location -LiteralPath $root
try {
    & (Join-Path $root 'gradlew.bat') --console=plain :modelcore-composer:jar
    if ($LASTEXITCODE -ne 0) { throw 'ModelCore Composer build failed' }
    Copy-Item -LiteralPath (Join-Path $root 'composer\build\libs\ModelCore-Composer.jar') `
        -Destination (Join-Path $PSScriptRoot 'ModelCore-Composer.jar') -Force
    Get-Item -LiteralPath (Join-Path $PSScriptRoot 'ModelCore-Composer.jar') | Select-Object FullName, Length
} finally {
    Pop-Location
}
