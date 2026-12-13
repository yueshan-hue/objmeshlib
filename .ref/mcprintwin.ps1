Add-Type @"
using System;
using System.Runtime.InteropServices;
using System.Text;
using System.Drawing;
public class Pw {
    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
    public delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int c);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
    [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr h, IntPtr hdc, uint flags);
    [DllImport("user32.dll")] public static extern IntPtr GetWindowDC(IntPtr h);
    [DllImport("user32.dll")] public static extern int ReleaseDC(IntPtr h, IntPtr dc);
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int L,T,R,B; }
}
"@
Add-Type -AssemblyName System.Drawing

$found = @()
$cb = [Pw+EnumProc]{
    param($h, $l)
    $sb = New-Object System.Text.StringBuilder 256
    [Pw]::GetWindowText($h, $sb, 256) | Out-Null
    if ($sb.ToString() -like '*Minecraft*' -and [Pw]::IsWindowVisible($h)) { $script:found += $h }
    return $true
}
[Pw]::EnumWindows($cb, [IntPtr]::Zero) | Out-Null
if ($found.Count -eq 0) { 'no window'; exit }
$h = $found[0]
$r = New-Object Pw+RECT
[Pw]::GetWindowRect($h, [ref]$r) | Out-Null
$w = $r.R - $r.L; $ht = $r.B - $r.T
'rect: ' + $w + 'x' + $ht
$bmp = New-Object System.Drawing.Bitmap($w, $ht)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$dc = $g.GetHdc()
[Pw]::PrintWindow($h, $dc, 2) | Out-Null   # PW_RENDERFULLCONTENT
$g.ReleaseHdc($dc)
$g.Dispose()
$out = Join-Path $PSScriptRoot ('mcprint-' + (Get-Date -Format 'HHmmss') + '.png')
$bmp.Save($out); $bmp.Dispose()
'saved: ' + $out
