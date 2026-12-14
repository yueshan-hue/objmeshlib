param(
  [string] $Root = 'E:\objdev',
  [string] $From = '1.1.0',
  [string] $To = '1.2.0'
)

# 把库版本号 From -> To 一次性落到所有引用点；只碰库自身的版本串，
# 不动 NeoForge 的 [21.1.0,) 之类的范围。
$files = @(
  "$Root\gradle.properties",
  "$Root\README.md",
  "$Root\examples\aaa\gradle.properties",
  "$Root\examples\aaa\src\main\resources\META-INF\neoforge.mods.toml",
  "$Root\examples\objmeshlib-consumer\gradle.properties",
  "$Root\examples\objmeshlib-consumer\src\main\resources\META-INF\neoforge.mods.toml"
)
$md = Get-ChildItem -Path "$Root\docs" -Filter '*.md' | Select-Object -ExpandProperty FullName
$files += $md

$enc = New-Object System.Text.UTF8Encoding($false)
foreach ($f in $files) {
  if (-not (Test-Path -LiteralPath $f)) { continue }
  $text = [System.IO.File]::ReadAllText($f)
  $orig = $text
  $text = $text -replace "objmeshlib-$From", "objmeshlib-$To"
  $text = $text -replace "mod_version=$From", "mod_version=$To"
  $text = $text -replace "objmeshlib_version=$From", "objmeshlib_version=$To"
  $text = $text -replace "\[$From,\)", "[$To,)"
  if ($text -ne $orig) {
    [System.IO.File]::WriteAllText($f, $text, $enc)
    "updated: $f"
  }
}
