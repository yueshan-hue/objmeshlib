# examples/aaa 的 gradle 入口（与 dev.ps1 同一套本机环境，只是工作目录换成示例工程）。
# 用法：powershell -NoProfile -File .ref/aaacmd.ps1 compileJava
param(
  [Parameter(Position = 0, ValueFromRemainingArguments = $true)]
  [string[]] $Tasks = @('compileJava')
)
$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
Set-Location 'E:\objdev\examples\aaa'
if (-not $Tasks) { $Tasks = @('compileJava') }
& .\gradlew.bat @Tasks --offline --console=plain
exit $LASTEXITCODE
