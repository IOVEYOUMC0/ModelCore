param(
    [string]$Server,
    [string]$Jdk,
    [string]$Jimfs
)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
if ($Jdk) {
    $env:JAVA_HOME = $Jdk
}
$serverLibs = Join-Path $PSScriptRoot '..\build\paper-libs'
$gradleArgs = @('--console=plain', '--max-workers=2', ':modelcore-plugin:jar')
if (Test-Path -LiteralPath $serverLibs -PathType Container) {
    $gradleArgs += "-PpaperLibs=$((Resolve-Path -LiteralPath $serverLibs).Path)"
}
if ($Server) {
    Write-Warning '-Server is retained for command compatibility; Paper is resolved from Gradle or build/paper-libs.'
}
if ($Jimfs) {
    Write-Warning '-Jimfs is no longer used by the Java converter tests.'
}
Push-Location -LiteralPath $root
try {
    & (Join-Path $root 'gradlew.bat') @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw 'ModelCore plugin build failed' }
    Copy-Item -LiteralPath (Join-Path $root 'plugin\build\libs\ModelCore.jar') `
        -Destination (Join-Path $PSScriptRoot 'ModelCore.jar') -Force
    Get-Item -LiteralPath (Join-Path $PSScriptRoot 'ModelCore.jar') | Select-Object FullName, Length
} finally {
    Pop-Location
}
