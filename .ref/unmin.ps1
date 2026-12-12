# Un-minimizes and foregrounds the dev Minecraft window. Windows reports a minimized
# top-level window with a rect at -25600,-25600, and SetForegroundWindow is refused while
# another process owns the foreground, so a synthetic Alt key is pressed first to lift that
# restriction (the standard workaround).
param([int]$ProcId = 0)
Add-Type @"
using System;
using System.Text;
using System.Runtime.InteropServices;
public static class W2 {
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int cmd);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern void keybd_event(byte vk, byte scan, uint flags, IntPtr extra);
    [DllImport("user32.dll")] public static extern bool AllowSetForegroundWindow(int pid);
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int l, t, r, b; }
}
"@
$p = Get-Process -Id $ProcId
$h = $p.MainWindowHandle
if ($h -eq [IntPtr]::Zero) { Write-Output "no main window"; exit 1 }
Write-Output ("hwnd " + $h + " iconic=" + [W2]::IsIconic($h))
[W2]::keybd_event(0x12, 0, 0, [IntPtr]::Zero)   # VK_MENU down
[W2]::keybd_event(0x12, 0, 2, [IntPtr]::Zero)   # VK_MENU up
[W2]::ShowWindow($h, 9) | Out-Null              # SW_RESTORE
[W2]::AllowSetForegroundWindow($p.Id) | Out-Null
[W2]::SetForegroundWindow($h) | Out-Null
Start-Sleep -Milliseconds 400
$r = New-Object W2+RECT
[void][W2]::GetWindowRect($h, [ref]$r)
Write-Output ("after: iconic=" + [W2]::IsIconic($h) + " rect=" + $r.l + "," + $r.t + ".." + $r.r + "," + $r.b + " fg=" + ([W2]::GetForegroundWindow() -eq $h))
