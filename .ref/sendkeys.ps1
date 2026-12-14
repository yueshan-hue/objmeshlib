param(
    [int]$Delay1 = 2500,
    [int]$Delay2 = 2500,
    [switch]$Third,
    [int]$Delay3 = 2000
)
Add-Type @"
using System;
using System.Runtime.InteropServices;
using System.Text;
public class Sk {
    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
    public delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int c);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("kernel32.dll")] public static extern uint GetCurrentThreadId();
    [DllImport("user32.dll")] public static extern bool AttachThreadInput(uint a, uint b, bool f);
    [DllImport("user32.dll")] public static extern bool keybd_event(byte vk, byte sc, uint f, IntPtr e);
}
"@
$script:h = [IntPtr]::Zero
$cb = [Sk+EnumProc]{
    param($h, $l)
    $sb = New-Object System.Text.StringBuilder 512
    [Sk]::GetWindowText($h, $sb, 512) | Out-Null
    if ($sb.ToString() -like '*Minecraft*' -and [Sk]::IsWindowVisible($h)) { $script:h = $h }
    return $true
}
[Sk]::EnumWindows($cb, [IntPtr]::Zero) | Out-Null
if ($script:h -eq [IntPtr]::Zero) { Write-Output 'no Minecraft window'; exit 1 }
Write-Output ("hwnd=" + $script:h)
[Sk]::ShowWindow($script:h, 9) | Out-Null
$fg = [Sk]::GetForegroundWindow()
$fgTid = [Sk]::GetWindowThreadProcessId($fg, [ref]([uint32]0))
$curTid = [Sk]::GetCurrentThreadId()
[Sk]::AttachThreadInput($curTid, $fgTid, $true) | Out-Null
[Sk]::keybd_event(0x12, 0, 0, [IntPtr]::Zero) | Out-Null
[Sk]::keybd_event(0x12, 0, 2, [IntPtr]::Zero) | Out-Null
[Sk]::SetForegroundWindow($script:h) | Out-Null
[Sk]::AttachThreadInput($curTid, $fgTid, $false) | Out-Null
Start-Sleep -Milliseconds 800

function Send-Enter {
    [Sk]::keybd_event(0x0D, 0, 0, [IntPtr]::Zero) | Out-Null
    Start-Sleep -Milliseconds 60
    [Sk]::keybd_event(0x0D, 0, 2, [IntPtr]::Zero) | Out-Null
}

Send-Enter
Write-Output 'sent enter #1 (back to world list)'
Start-Sleep -Milliseconds $Delay1
Send-Enter
Write-Output 'sent enter #2 (play selected world)'
if ($Third) {
    Start-Sleep -Milliseconds $Delay2
    Send-Enter
    Write-Output 'sent enter #3'
}
Write-Output ('foreground now: ' + [Sk]::GetForegroundWindow())
