$src = Join-Path (Split-Path $PSScriptRoot -Parent) 'src\main'
$files = Get-ChildItem -Recurse -Path $src -Include *.java,*.json -File
foreach ($f in $files) {
    $m = Select-String -Path $f.FullName -Pattern 'Attachment|AttachClient|ObjAttachment|ModelPreview|PreviewScreen|DebugConfigAutoSave|putLoose|BbAnimationLoader|ObjMeshLib\.own\(|preview'
    if ($m) {
        foreach ($x in $m) { '{0}:{1}: {2}' -f $x.Path.Replace($src, ''), $x.LineNumber, $x.Line.Trim() }
    }
}
'--- file count: ' + $files.Count
