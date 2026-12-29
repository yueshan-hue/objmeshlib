# 跑实体桥 A/B 取证（AbTestProbe）：直连 AaaTest 存档，-PabTest 打开探针
param(
  [string] $Log = 'E:\objdev\.ref\aaa-ab-run1.log',
  [string] $World = 'AaaTest'
)
$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
Set-Location 'E:\objdev\examples\aaa'
& .\gradlew.bat runClient "-PquickWorld=$World" -PabTest --offline --console=plain *> $Log
exit $LASTEXITCODE
