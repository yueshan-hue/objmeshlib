param(
  [string] $Dir = 'E:\objdev\docs',
  [Parameter(Mandatory = $true)][int] $From,
  [Parameter(Mandatory = $true)][int] $To
)
$file = Get-ChildItem -LiteralPath $Dir -Filter '*.md' | Select-Object -First 1
"target: $($file.FullName)"
$lines = [System.IO.File]::ReadAllLines($file.FullName)
"before: $($lines.Length) lines"
$out = @()
if ($From -gt 1) { $out += $lines[0..($From - 2)] }
if ($To -lt $lines.Length) { $out += $lines[$To..($lines.Length - 1)] }
[System.IO.File]::WriteAllLines($file.FullName, $out, (New-Object System.Text.UTF8Encoding($false)))
"after: $($out.Length) lines (removed $($From)..$($To))"
"head of removed: " + $lines[$From - 1]
"first kept after: " + $lines[$To]
