# Captures the desktop to a PNG and dumps the geometry of every top-level window that
# belongs to the dev client, so the "ComputerUse cannot see the Minecraft window"
# mismatch can be judged from hard evidence instead of guesses.
param(
    [int]$ProcId = 0,
    [string]$Out = 'E:\1.21.1obj预览\.ref\tmp\shot.png'
)
Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.Windows.Forms
Add-Type @"
using System;
using System.Text;
using System.Runtime.InteropServices;
public static class Win {
    public delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
    [DllImport("user32.dll")] public static extern int GetWindowThreadProcessId(IntPtr h, out int pid);
    [DllImport("user32.dll")] public static extern int GetWindowTextW(IntPtr h, StringBuilder s, int max);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int l, t, r, b; }
}
"@
$dir = Split-Path $Out
if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }

$b = [System.Windows.Forms.SystemInformation]::VirtualScreen
$bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.CopyFromScreen($b.X, $b.Y, 0, 0, $bmp.Size)
$bmp.Save($Out, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
Write-Output ("saved " + $Out + " " + $b.Width + "x" + $b.Height)

$rows = New-Object System.Collections.Generic.List[string]
$cb = [Win+EnumProc] {
    param($h, $l)
    $pid2 = 0
    [void][Win]::GetWindowThreadProcessId($h, [ref]$pid2)
    if ($ProcId -eq 0 -or $pid2 -eq $ProcId) {
        $sb = New-Object System.Text.StringBuilder 512
        [void][Win]::GetWindowTextW($h, $sb, 512)
        $t = $sb.ToString()
        if ($t.Length -gt 0) {
            $r = New-Object Win+RECT
            [void][Win]::GetWindowRect($h, [ref]$r)
            $rows.Add(("hwnd=" + $h + " vis=" + [Win]::IsWindowVisible($h) + " rect=" + $r.l + "," + $r.t + ".." + $r.r + "," + $r.b + " pid=" + $pid2 + " '" + $t + "'"))
        }
    }
    return $true
}
[void][Win]::EnumWindows($cb, [IntPtr]::Zero)
foreach ($line in $rows) { Write-Output $line }
Write-Output ("foreground hwnd = " + [Win]::GetForegroundWindow())
