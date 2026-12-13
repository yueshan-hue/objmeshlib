# Build entry for the consumer example (examples/objmeshlib-consumer).
# Same two machine workarounds as dev.ps1 (broken JAVA_HOME ct.sym, non-ASCII
# GRADLE_USER_HOME breaking the @argfile daemon launch).
param(
  [Parameter(Position = 0, ValueFromRemainingArguments = $true)]
  [string[]] $Tasks = @('compileJava')
)

$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'

Set-Location 'E:\objdev\examples\objmeshlib-consumer'
if (-not $Tasks) { $Tasks = @('compileJava') }
& .\gradlew.bat @Tasks --offline --console=plain
exit $LASTEXITCODE
