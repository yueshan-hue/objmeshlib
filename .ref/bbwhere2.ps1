$ErrorActionPreference = 'SilentlyContinue'
$out = New-Object System.Collections.Generic.List[string]

function Esc([string]$s) {
  $sb = New-Object System.Text.StringBuilder
  foreach ($ch in $s.ToCharArray()) {
    $code = [int]$ch
    if ($code -lt 128) { [void]$sb.Append($ch) } else { [void]$sb.Append('\u' + ('{0:x4}' -f $code)) }
  }
  return $sb.ToString()
}

$out.Add('--- E:\ directories ---')
foreach ($d in [System.IO.Directory]::GetDirectories('E:\')) {
  $out.Add((Esc $d))
}

$out.Add('--- E:\blockbench* candidates ---')
foreach ($d in [System.IO.Directory]::GetDirectories('E:\')) {
  if ($d -match '(?i)block') {
    $out.Add((Esc $d) + '  exists=' + [string](Test-Path -LiteralPath $d))
    foreach ($sub in [System.IO.Directory]::GetFileSystemEntries($d)) {
      $out.Add('    ' + (Esc $sub))
    }
  }
}

$out.Add('--- loader path check ---')
$p = 'E:/blockbench' + [char]0x63D2 + [char]0x4EF6 + '/blockbench-mcp-plugin-1.5.0/lib/mcp.js'
$out.Add((Esc $p) + '  exists=' + [string](Test-Path -LiteralPath $p))

[System.IO.File]::WriteAllLines('E:\1.21.1obj' + [char]0x9884 + [char]0x89C8 + '\.ref\bbwhere.out', $out, (New-Object System.Text.UTF8Encoding($false)))
Write-Output ('wrote ' + $out.Count + ' lines')
