Add-Type @"
using System;
using System.Runtime.InteropServices;
using System.Text;
public class Win2 {
    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
    public delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int c);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
    [DllImport("user32.dll")] public static extern bool MoveWindow(IntPtr h, int x, int y, int w, int ht, bool r);
    [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int w, int ht, uint flags);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("kernel32.dll")] public static extern uint GetCurrentThreadId();
    [DllImport("user32.dll")] public static extern bool AttachThreadInput(uint a, uint b, bool f);
    [DllImport("user32.dll")] public static extern uint keybd_event(byte vk, byte sc, uint f, IntPtr e);
    public static readonly IntPtr HWND_TOPMOST = new IntPtr(-1);
    public static readonly IntPtr HWND_NOTOPMOST = new IntPtr(-2);
}
"@
Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.Windows.Forms

$found = @()
$cb = [Win2+EnumProc]{
    param($h, $l)
    $sb = New-Object System.Text.StringBuilder 256
    [Win2]::GetWindowText($h, $sb, 256) | Out-Null
    $t = $sb.ToString()
    if ($t -like '*Minecraft*' -and [Win2]::IsWindowVisible($h)) { $script:found += $h }
    return $true
}
[Win2]::EnumWindows($cb, [IntPtr]::Zero) | Out-Null
if ($found.Count -eq 0) { 'no Minecraft window'; exit }
$h = $found[0]
'handle: ' + $h
[Win2]::ShowWindow($h, 9) | Out-Null
[Win2]::MoveWindow($h, 60, 60, 1280, 720, $true) | Out-Null
# foreground-unlock trick
$fg = [Win2]::GetForegroundWindow()
$fgTid = [Win2]::GetWindowThreadProcessId($fg, [ref]([uint32]0))
$curTid = [Win2]::GetCurrentThreadId()
[Win2]::AttachThreadInput($curTid, $fgTid, $true) | Out-Null
[Win2]::keybd_event(0x12, 0, 0, [IntPtr]::Zero) | Out-Null  # alt down
[Win2]::keybd_event(0x12, 0, 2, [IntPtr]::Zero) | Out-Null  # alt up
[Win2]::SetWindowPos($h, [Win2]::HWND_TOPMOST, 0,0,0,0, 0x0047) | Out-Null
[Win2]::SetForegroundWindow($h) | Out-Null
[Win2]::SetWindowPos($h, [Win2]::HWND_NOTOPMOST, 0,0,0,0, 0x0047) | Out-Null
[Win2]::AttachThreadInput($curTid, $fgTid, $false) | Out-Null
Start-Sleep -Milliseconds 2000
'b = ' + [Win2]::GetForegroundWindow()
$b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
$bmp = New-Object System.Drawing.Bitmap($b.Width, $b.Height)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.CopyFromScreen($b.X, $b.Y, 0, 0, $bmp.Size)
$out = Join-Path $PSScriptRoot ('mcwin2-' + (Get-Date -Format 'HHmmss') + '.png')
$bmp.Save($out); $g.Dispose(); $bmp.Dispose()
'saved: ' + $out
