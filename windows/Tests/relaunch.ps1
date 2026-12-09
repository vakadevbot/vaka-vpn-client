param([Parameter(Mandatory)][string]$Executable)
$ErrorActionPreference = 'Stop'
Add-Type -Name Desktop -Namespace VakaTest -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll")]
public static extern bool ShowWindowAsync(System.IntPtr hwnd, int command);
[System.Runtime.InteropServices.DllImport("user32.dll")]
public static extern bool IsWindowVisible(System.IntPtr hwnd);
[System.Runtime.InteropServices.DllImport("user32.dll")]
public static extern bool PostMessage(System.IntPtr hwnd, uint message, System.IntPtr wParam, System.IntPtr lParam);
'@
$first = Start-Process $Executable -ArgumentList "--background" -PassThru
try {
    if (!$first.WaitForInputIdle(15000)) { throw 'Background startup did not initialize' }
    $first.Refresh()
    if ($first.HasExited -or $first.MainWindowHandle -ne [IntPtr]::Zero) { throw 'Background startup unexpectedly showed a window' }
    $launcher = Start-Process $Executable -PassThru
    try {
        if (!$launcher.WaitForExit(15000) -or $launcher.ExitCode -ne 0) { throw 'Shortcut did not activate background client' }
    } finally { $launcher.Dispose() }
    $end = [DateTime]::UtcNow.AddSeconds(25)
    do {
        $first.Refresh()
        $window = $first.MainWindowHandle
        if ($first.HasExited) { throw 'First client exited during startup' }
        if ([DateTime]::UtcNow -gt $end) { throw 'Client did not show a window' }
        Start-Sleep -Milliseconds 100
    } until ($window -ne [IntPtr]::Zero)
    foreach ($attempt in 1..2) {
        if ($attempt -eq 1) { [void][VakaTest.Desktop]::ShowWindowAsync($window, 6) }
        else { [void][VakaTest.Desktop]::PostMessage($window, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero) }
        $end = [DateTime]::UtcNow.AddSeconds(5)
        while ([VakaTest.Desktop]::IsWindowVisible($window)) {
            if ([DateTime]::UtcNow -gt $end) { throw 'Window did not hide in tray' }
            Start-Sleep -Milliseconds 50
        }
        $second = Start-Process $Executable -PassThru
        try {
            if (!$second.WaitForExit(15000) -or $second.ExitCode -ne 0) { throw 'Second launch did not hand off' }
        } finally {
            if (!$second.HasExited) { $second.Kill() }
            $second.Dispose()
        }
        $end = [DateTime]::UtcNow.AddSeconds(5)
        while (![VakaTest.Desktop]::IsWindowVisible($window)) {
            if ([DateTime]::UtcNow -gt $end) { throw 'Original window did not return' }
            Start-Sleep -Milliseconds 50
        }
        $first.Refresh()
        if ($first.HasExited -or $first.MainWindowHandle -ne $window) { throw 'The original process/window was replaced' }
    }
} finally {
    if (!$first.HasExited) { $first.Kill(); $first.WaitForExit() }
    $first.Dispose()
}
