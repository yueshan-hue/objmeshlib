$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.IO.Compression.FileSystem

"=== ct.sym release prefixes (D:\) ==="
$z = [System.IO.Compression.ZipFile]::OpenRead('D:\lib\ct.sym')
$z.Entries | ForEach-Object { ($_.FullName -split '/')[0] } | Group-Object | Sort-Object Name |
  ForEach-Object { "  {0,-12} {1}" -f $_.Name, $_.Count }
"meta-index present: " + [bool]($z.Entries | Where-Object { $_.FullName -eq 'meta-index' })
$z.Dispose()

"`n=== javac stderr captured ==="
$tmp = Join-Path $PSScriptRoot 'tmp'
New-Item -ItemType Directory -Path $tmp | Out-Null
Set-Content -Path (Join-Path $tmp 'H.java') -Value 'public class H {}' -Encoding ASCII
foreach ($rel in '8','17','21','99') {
  $errf = Join-Path $tmp "e$rel.txt"
  Start-Process -FilePath 'D:\bin\javac.exe' -ArgumentList @('-J-Duser.language=en','--release',$rel,'-d',$tmp,(Join-Path $tmp 'H.java')) -NoNewWindow -Wait -RedirectStandardError $errf -RedirectStandardOutput (Join-Path $tmp "o$rel.txt") | Out-Null
  "--- release $rel ---"
  Get-Content $errf
}

"`n=== searching for other javac.exe ==="
$cands = @('C:\Program Files','C:\Program Files (x86)','C:\Users\' + $env:USERNAME + '\.gradle\jdks','C:\Users\' + $env:USERNAME + '\.jdks','D:\Program Files','D:\HMCL-3.5.8','E:\Qoder IDE','D:\Qoder IDE','E:\cursor','E:\Microsoft VS Code','C:\Users\' + $env:USERNAME + '\AppData\Local\Programs','D:\Program Files (x86)')
$hits = New-Object System.Collections.Generic.List[string]
foreach ($c in $cands) {
  if (-not (Test-Path $c)) { continue }
  $hits += (Get-ChildItem -Path $c -Recurse -Depth 5 -Filter 'javac.exe' -File).FullName
}
$hits | Sort-Object -Unique
