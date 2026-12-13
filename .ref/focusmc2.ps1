Add-Type @"
using System;
using System.Runtime.InteropServices;
using System.Text;
public class Win {
    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
    public delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int c);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
    [DllImport("user32.dll")] public static extern bool MoveWindow(IntPtr h, int x, int y, int w, int ht, bool r);
}
"@
Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.Windows.Forms

$found = @()
$cb = [Win+EnumProc]{
    param($h, $l)
    $sb = New-Object System.Text.StringBuilder 256
    [Win]::GetWindowText($h, $sb, 256) | Out-Null
    $t = $sb.ToString()
    if ($t -like '*Minecraft*' -and [Win]::IsWindowVisible($h)) {
        $script:found += [pscustomobject]@{ H = $h; T = $t }
    }
    return $true
}
[Win]::EnumWindows($cb, [IntPtr]::Zero) | Out-Null
foreach ($w in $found) { 'win: ' + $w.H + ' | ' + $w.T }
if ($found.Count -gt 0) {
    $h = $found[0].H
    [Win]::ShowWindow($h, 9) | Out-Null   # SW_RESTORE
    [Win]::MoveWindow($h, 40, 40, 1280, 720, $true) | Out-Null
    [Win]::SetForegroundWindow($h) | Out-Null
    Start-Sleep -Milliseconds 1500
    $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $bmp = New-Object System.Drawing.Bitmap($b.Width, $b.Height)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.CopyFromScreen($b.X, $b.Y, 0, 0, $bmp.Size)
    $out = Join-Path $PSScriptRoot ('mcwin-' + (Get-Date -Format 'HHmmss') + '.png')
    $bmp.Save($out); $g.Dispose(); $bmp.Dispose()
    'saved: ' + $out
} else {
    'no Minecraft window found'
}
