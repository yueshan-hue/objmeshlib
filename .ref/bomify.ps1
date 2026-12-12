# Re-save a script file as UTF-8 WITH BOM so PowerShell 5.1 reads its literals correctly.
# Usage: powershell -File bomify.ps1 <file> [<file2> ...]
param(
  [Parameter(Mandatory = $true, Position = 0, ValueFromRemainingArguments = $true)]
  [string[]] $Files
)

$utf8Bom = New-Object System.Text.UTF8Encoding($true)
foreach ($f in $Files) {
  $full = (Resolve-Path -LiteralPath $f).Path
  $text = [System.IO.File]::ReadAllText($full, [System.Text.Encoding]::UTF8)
  [System.IO.File]::WriteAllText($full, $text, $utf8Bom)
  Write-Output ('bomified: ' + $full)
}
