param(
  [string] $Log = 'E:\objdev\.ref\server-run.log'
)
# 起 dedicated server 并把全部输出写进日志，便于无人值守核对「零客户端类加载」。
& 'E:\objdev\run-server.ps1' *> $Log
exit $LASTEXITCODE
