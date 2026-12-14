param(
  [string] $Log = 'E:\objdev\.ref\aaa-run1.log'
)
$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
Set-Location 'E:\objdev\examples\aaa'
& .\gradlew.bat runClient -PquickWorld=AaaTest -PdevShot --offline --console=plain *> $Log
exit $LASTEXITCODE
