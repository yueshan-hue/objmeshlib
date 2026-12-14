param(
  [Parameter(Mandatory = $true)][string] $ProjectDir,
  [Parameter(Position = 1, ValueFromRemainingArguments = $true)]
  [string[]] $Tasks = @('compileJava')
)
$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
Set-Location $ProjectDir
& .\gradlew.bat @Tasks --offline --console=plain
exit $LASTEXITCODE
