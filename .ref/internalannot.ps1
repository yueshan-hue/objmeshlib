param([string] $Root = 'E:\objdev\src\main\java\net\objmeshlib\internal')

# 给 internal 包里尚未标注的顶层类型补 @ApiStatus.Internal（约束 2：api 稳定 / impl 内部）。
# 只做两件事：在最后一个 import 之后插入 import，在顶层类型声明前插入注解；已有注解的跳过。
$enc = New-Object System.Text.UTF8Encoding($false)
$changed = @()
Get-ChildItem -Recurse -Path $Root -Filter *.java | ForEach-Object {
  $path = $_.FullName
  $lines = [System.IO.File]::ReadAllLines($path)
  $joined = [string]::Join("`n", $lines)
  if ($joined -match 'ApiStatus\.Internal') { return }

  # 顶层类型声明：行首（无缩进）的 class/enum/interface，可能带 public/final/abstract
  $declIdx = -1
  for ($i = 0; $i -lt $lines.Length; $i++) {
    if ($lines[$i] -match '^(public\s+)?(final\s+)?(abstract\s+)?(class|enum|interface|record)\s+\w') { $declIdx = $i; break }
  }
  if ($declIdx -lt 0) { "SKIP (no top-level type): $path"; return }

  $lastImport = -1
  for ($i = 0; $i -lt $declIdx; $i++) {
    if ($lines[$i] -match '^import\s') { $lastImport = $i }
  }

  $out = New-Object System.Collections.Generic.List[string]
  $needImport = $true
  for ($i = 0; $i -lt $lines.Length; $i++) {
    if ($i -eq $lastImport) {
      $out.Add($lines[$i])
      $out.Add('import org.jetbrains.annotations.ApiStatus;')
      $needImport = $false
      continue
    }
    if ($i -eq $declIdx) {
      $out.Add('@ApiStatus.Internal')
    }
    $out.Add($lines[$i])
  }
  if ($needImport) {
    # 没有任何 import：插在 package 行之后
    for ($i = 0; $i -lt $out.Count; $i++) {
      if ($out[$i] -match '^package\s') { $out.Insert($i + 1, 'import org.jetbrains.annotations.ApiStatus;'); break }
    }
  }
  [System.IO.File]::WriteAllLines($path, $out, $enc)
  $changed += $_.Name
}
"annotated:"
$changed | ForEach-Object { "  $_" }
