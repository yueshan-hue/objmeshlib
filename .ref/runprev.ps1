# Launch the dev client straight into a world so /objpreview can self-verify.
# Same two environment workarounds as dev.ps1 (broken ct.sym in D:\, non-ASCII
# GRADLE_USER_HOME breaking the Gradle worker daemon argfile).
param(
  [string] $World = 'preview',
  [string[]] $Extra = @()
)

$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'

Set-Location 'E:\objdev'
$tasks = @('runClient', "--offline", "--console=plain", "-PquickWorld=$World")
if ($Extra) { $tasks += $Extra }
& .\gradlew.bat @tasks
exit $LASTEXITCODE
