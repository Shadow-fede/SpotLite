# Toglie dalla barra delle applicazioni le finestre del processo indicato (il player Edge/Chrome
# in background di SpotLite). La finestra resta aperta (fuori schermo, 1x1) cosi' l'audio continua:
# diventa solo una "tool window", che Windows non mostra nella barra ne' in Alt+Tab.
# Uso: powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -File hide_taskbar.ps1 <pid> [secondi]
param([int]$TargetPid, [int]$TimeoutSec = 20)

Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;

public static class SpotLiteTaskbar {
    private delegate bool EnumProc(IntPtr hWnd, IntPtr lParam);
    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumProc f, IntPtr l);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] private static extern IntPtr GetWindow(IntPtr h, uint cmd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetClassName(IntPtr h, StringBuilder s, int n);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] private static extern IntPtr GetWindowLongPtr(IntPtr h, int i);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW")] private static extern IntPtr SetWindowLongPtr(IntPtr h, int i, IntPtr v);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr h, int cmd);

    private const int GWL_EXSTYLE = -20;
    private const long WS_EX_TOOLWINDOW = 0x00000080L;
    private const long WS_EX_APPWINDOW = 0x00040000L;
    private const uint GW_OWNER = 4;
    private const int SW_HIDE = 0;
    private const int SW_SHOWNOACTIVATE = 4;

    /** Restituisce quante finestre sono state tolte dalla barra (0 se non ce n'erano ancora). */
    public static int Hide(uint targetPid) {
        int count = 0;
        EnumWindows((h, l) => {
            uint pid;
            GetWindowThreadProcessId(h, out pid);
            if (pid != targetPid || !IsWindowVisible(h) || GetWindow(h, GW_OWNER) != IntPtr.Zero) return true;
            StringBuilder cls = new StringBuilder(256);
            GetClassName(h, cls, cls.Capacity);
            if (!cls.ToString().StartsWith("Chrome_WidgetWin")) return true;
            long ex = GetWindowLongPtr(h, GWL_EXSTYLE).ToInt64();
            if ((ex & WS_EX_TOOLWINDOW) != 0 && (ex & WS_EX_APPWINDOW) == 0) { count++; return true; }
            ShowWindow(h, SW_HIDE);
            SetWindowLongPtr(h, GWL_EXSTYLE, new IntPtr((ex | WS_EX_TOOLWINDOW) & ~WS_EX_APPWINDOW));
            ShowWindow(h, SW_SHOWNOACTIVATE);
            count++;
            return true;
        }, IntPtr.Zero);
        return count;
    }
}
'@

$deadline = (Get-Date).AddSeconds($TimeoutSec)
do {
    if (-not (Get-Process -Id $TargetPid -ErrorAction SilentlyContinue)) { exit 2 }
    $n = [SpotLiteTaskbar]::Hide([uint32]$TargetPid)
    if ($n -gt 0) {
        # Edge a volte ricrea la finestra subito dopo il caricamento: un secondo passaggio la copre
        Start-Sleep -Milliseconds 1500
        [void][SpotLiteTaskbar]::Hide([uint32]$TargetPid)
        Write-Output "nascoste: $n"
        exit 0
    }
    Start-Sleep -Milliseconds 300
} while ((Get-Date) -lt $deadline)
exit 1
