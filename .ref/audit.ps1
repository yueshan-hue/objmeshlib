param([string] $Root = 'E:\objdev\src\main\java\net\objmeshlib')

# 交付前自检脚本（只读，不改代码）：
#  1) internal 包每个类都必须标 @ApiStatus.Internal
#  2) 库里不得出现使用方命名空间 / 示例资产名
#  3) 库里不得出现替调用方自动注册模型的 @SubscribeEvent
$ErrorActionPreference = 'Stop'

"== internal 缺少 @ApiStatus.Internal 的文件 =="
Get-ChildItem -Recurse -Path (Join-Path $Root 'internal') -Filter *.java | ForEach-Object {
  $t = Get-Content -Raw -LiteralPath $_.FullName
  if ($t -notmatch 'ApiStatus\.Internal') { "  " + $_.FullName }
}

"== 库里出现使用方/示例命名或路径 =="
$pat = '\baaa\b|consumermod|beacon\.obj|example/models|assets/aaa'
Get-ChildItem -Recurse -Path $Root -Filter *.java | ForEach-Object {
  $hits = Select-String -Path $_.FullName -Pattern $pat -CaseSensitive:$false
  foreach ($h in $hits) { "  " + $_.Name + ":" + $h.LineNumber + " " + $h.Line.Trim() }
}

"== 库内 @SubscribeEvent 清单（应只有装配/生命周期，不含模型注册） =="
Get-ChildItem -Recurse -Path $Root -Filter *.java | ForEach-Object {
  $hits = Select-String -Path $_.FullName -Pattern '@SubscribeEvent'
  foreach ($h in $hits) { "  " + $_.Name + ":" + $h.LineNumber }
}

"== api 包公开方法里含 String 形参的签名（人工确认均为语义名而非路径） =="
Get-ChildItem -Recurse -Path (Join-Path $Root 'api') -Filter *.java | ForEach-Object {
  $hits = Select-String -Path $_.FullName -Pattern 'public .*\(.*String '
  foreach ($h in $hits) { "  " + $_.Name + ":" + $h.LineNumber + " " + $h.Line.Trim() }
}

"== 资源重载 / 缓存键 / 代数（前 30 条） =="
$rows = @()
Get-ChildItem -Recurse -Path $Root -Filter *.java | ForEach-Object {
  $hits = Select-String -Path $_.FullName -Pattern 'generation\(\)|ConcurrentHashMap|CopyOnWriteArrayList|AtomicLong|ReloadListener'
  foreach ($h in $hits) { $rows += ("  " + $_.Name + ":" + $h.LineNumber + " " + $h.Line.Trim()) }
}
$rows | Select-Object -First 30
