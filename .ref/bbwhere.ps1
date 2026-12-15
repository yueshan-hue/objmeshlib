# Locate a Blockbench installation on this machine (read-only).
$ErrorActionPreference = 'SilentlyContinue'

$roots = @(
  (Join-Path $env:LOCALAPPDATA 'Programs'),
  $env:ProgramFiles,
  ${env:ProgramFiles(x86)},
  (Join-Path $env:LOCALAPPDATA 'Programs\Blockbench'),
  'D:\', 'E:\'
)

Write-Output '--- shallow exe search ---'
foreach ($r in $roots) {
  if (-not (Test-Path $r)) { continue }
  $hits = Get-ChildItem -Path $r -Filter 'Blockbench*.exe' -File -Depth 2
  foreach ($h in $hits) { Write-Output ("exe {0}" -f $h.FullName) }
}

Write-Output '--- uninstall registry entries ---'
$keys = @(
  'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*',
  'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*',
  'HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*'
)
foreach ($k in $keys) {
  foreach ($p in (Get-ItemProperty $k)) {
    if ($p.DisplayName -match 'Blockbench') {
      Write-Output ("name={0} install={1} exe={2}" -f $p.DisplayName, $p.InstallLocation, $p.DisplayIcon)
    }
  }
}

Write-Output '--- appdata dirs ---'
foreach ($d in @((Join-Path $env:APPDATA 'Blockbench'), (Join-Path $env:LOCALAPPDATA 'blockbench'), (Join-Path $env:LOCALAPPDATA 'Programs\blockbench'))) {
  Write-Output ("{0} exists={1}" -f $d, (Test-Path $d))
}

Write-Output '--- shortcuts ---'
$shellDirs = @([Environment]::GetFolderPath('Desktop'), [Environment]::GetFolderPath('StartMenu'), [Environment]::GetFolderPath('CommonDesktopDirectory'), [Environment]::GetFolderPath('CommonStartMenu'))
foreach ($sd in $shellDirs) {
  if (-not (Test-Path $sd)) { continue }
  foreach ($lnk in (Get-ChildItem -Path $sd -Recurse -Filter '*.lnk' -File)) {
    if ($lnk.Name -match 'lockbench') { Write-Output ("lnk {0}" -f $lnk.FullName) }
  }
}
Write-Output '--- done ---'
