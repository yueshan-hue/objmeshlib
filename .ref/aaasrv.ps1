param(
  [string] $Log = 'E:\objdev\.ref\aaa-server-run.log'
)
# 用 examples/aaa（外部 mod + 库 jar）跑一次 dedicated server，
# 输出全量写日志，便于无人值守核对「零客户端类加载」。
$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
Set-Location 'E:\objdev\examples\aaa'
& .\gradlew.bat runServer --offline --console=plain *> $Log
exit $LASTEXITCODE
