param(
  [string] $Ver = '1.2.0'
)
# 把刚构建出的库 jar 分发给两个只依赖 api 的示例工程
$src = "E:\objdev\build\libs\objmeshlib-$Ver.jar"
Get-Item $src | Select-Object Name, Length, LastWriteTime | Format-List
$dsts = @("E:\objdev\examples\aaa\libs\objmeshlib-$Ver.jar",
          "E:\objdev\examples\objmeshlib-consumer\libs\objmeshlib-$Ver.jar")
foreach ($d in $dsts) {
  if (Test-Path (Split-Path $d)) {
    Copy-Item -LiteralPath $src -Destination $d -Force
    "copied -> $d"
  } else {
    "missing dir, skipped -> $d"
  }
}
Get-ChildItem E:\objdev\examples\*\libs | Select-Object FullName, Length
