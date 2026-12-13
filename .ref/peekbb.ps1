$ErrorActionPreference = 'Stop'
$p = Join-Path (Split-Path $PSScriptRoot -Parent) 'examples\objmeshlib-consumer\src\main\resources\assets\consumermod\models\weapon\sword.bbmodel'
$j = Get-Content $p -Raw -Encoding UTF8 | ConvertFrom-Json
Write-Output ('model_format=' + $j.model_format + ' version=' + $j.version)
Write-Output ('groups: ' + (($j.groups | ForEach-Object { $_.name }) -join ' | '))
Write-Output ('bones/cubes top-level models: ' + (($j.models | ForEach-Object { $_.name + '[' + $_.type + ']' }) -join ' | '))
Write-Output ('animations: ' + (($j.animations | ForEach-Object { $_.name + ' len=' + $_.animation_length + ' loop=' + $_.loop }) -join ' | '))
Write-Output ('texture_groups: ' + (($j.texture_groups | ForEach-Object { $_.name }) -join ' | '))
Write-Output ('display keys: ' + (($j.display | Get-Member -MemberType NoteProperty | ForEach-Object { $_.Name }) -join ' | '))
