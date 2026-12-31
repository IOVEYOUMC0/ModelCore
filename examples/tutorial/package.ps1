# Run from the repository root after :modelcore-api:compileIntegrationExamples.
[CmdletBinding()]
param([switch] $Java21)
$ErrorActionPreference = 'Stop'
$output = if ($Java21) { 'api/build/paper-1.21.11' } else { 'api/build' }
$dir = "$output/classes/java/integrationExamples"
$target = "$output/examples/PressLesson.jar"
New-Item -ItemType Directory -Force -Path "$output/examples" | Out-Null
$classes = @(Get-ChildItem -LiteralPath "$dir/example" -File | Where-Object { $_.Name -match '^Scene(Example|Lesson)(\$.*)?\.class$' })
if ($classes.Count -lt 3) { throw 'Compile the API integration examples first.' }
$arguments = @('--create','--file',$target,'-C','examples/tutorial','plugin.yml','-C','examples/tutorial','scenes')
foreach ($entry in $classes) {
    $arguments += @('-C',$dir,"example/$($entry.Name)")
}
& jar @arguments
if ($LASTEXITCODE -ne 0) { throw 'Could not package PressLesson' }
Get-Item -LiteralPath $target | Select-Object FullName,Length
