# Runner for gradle with an init script (ASCII-only literals).
param(
  [Parameter(Position = 0)]
  [string] $Init = 'E:\objdev\.ref\dumpcp.gradle',
  [Parameter(Position = 1, ValueFromRemainingArguments = $true)]
  [string[]] $Tasks = @('dumpCp')
)

$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
Set-Location 'E:\objdev'
& .\gradlew.bat '-I' $Init @Tasks --offline --console=plain
exit $LASTEXITCODE
