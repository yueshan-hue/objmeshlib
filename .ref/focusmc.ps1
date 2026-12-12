# Brings the dev Minecraft window to the foreground. ComputerUse occasionally fails to
# enumerate the GLFW window while it is minimized or behind other windows. The title from
# MainWindowTitle is not unique enough for FindWindow, so the HWND comes from the process.
param([int]$ProcId = 0)
Add-Type @"
using System;
using System.Text;
using System.Runtime.InteropServices;
public static class Win32 {
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int cmd);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool BringWindowToTop(IntPtr h);
    [DllImport("user32.dll")] public static extern int GetWindowTextW(IntPtr h, StringBuilder s, int max);
}
"@
$procs = @(Get-Process java, javaw -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowHandle -ne 0 })
if ($ProcId -ne 0) { $procs = @($procs | Where-Object { $_.Id -eq $ProcId }) }
if ($procs.Count -eq 0) { Write-Output "no java process with a window"; exit 1 }
foreach ($p in $procs) {
    $sb = New-Object System.Text.StringBuilder 256
    [void][Win32]::GetWindowTextW($p.MainWindowHandle, $sb, 256)
    Write-Output ("pid " + $p.Id + " hwnd " + $p.MainWindowHandle + " title '" + $sb.ToString() + "'")
    [Win32]::ShowWindow($p.MainWindowHandle, 9) | Out-Null   # SW_RESTORE
    [Win32]::ShowWindow($p.MainWindowHandle, 5) | Out-Null   # SW_SHOW
    [Win32]::BringWindowToTop($p.MainWindowHandle) | Out-Null
    Write-Output ("  iconic=" + [Win32]::IsIconic($p.MainWindowHandle) + " visible=" + [Win32]::IsWindowVisible($p.MainWindowHandle) + " foreground=" + [Win32]::SetForegroundWindow($p.MainWindowHandle))
}
