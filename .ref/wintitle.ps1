Add-Type @"
using System;
using System.Runtime.InteropServices;
using System.Text;
public class Tw {
    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
    public delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int c);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int L,T,R,B; }
}
"@
$cb = [Tw+EnumProc]{
    param($h, $l)
    $sb = New-Object System.Text.StringBuilder 512
    [Tw]::GetWindowText($h, $sb, 512) | Out-Null
    $t = $sb.ToString()
    if ($t -and ([Tw]::IsWindowVisible($h))) {
        $pidOut = 0
        [Tw]::GetWindowThreadProcessId($h, [ref]$pidOut) | Out-Null
        if ($pidOut -eq $script:pidTarget) {
            $r = New-Object Tw+RECT
            [Tw]::GetWindowRect($h, [ref]$r) | Out-Null
            Write-Output ("hwnd={0} title=[{1}] rect={2}x{3}" -f $h, $t, ($r.R - $r.L), ($r.B - $r.T))
        }
    }
    return $true
}
$script:pidTarget = 38984
[Tw]::EnumWindows($cb, [IntPtr]::Zero) | Out-Null
Write-Output '--- all visible titles containing minecraft ---'
$cb2 = [Tw+EnumProc]{
    param($h, $l)
    $sb = New-Object System.Text.StringBuilder 512
    [Tw]::GetWindowText($h, $sb, 512) | Out-Null
    $t = $sb.ToString()
    if ($t -like '*inecraft*' -and [Tw]::IsWindowVisible($h)) {
        $pidOut = 0
        [Tw]::GetWindowThreadProcessId($h, [ref]$pidOut) | Out-Null
        Write-Output ("pid={0} title=[{1}]" -f $pidOut, $t)
    }
    return $true
}
[Tw]::EnumWindows($cb2, [IntPtr]::Zero) | Out-Null
