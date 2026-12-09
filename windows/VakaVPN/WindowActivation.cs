using System.Runtime.InteropServices;
using System.Windows.Interop;

namespace VakaVPN;

// The property stays on the HWND when WPF hides the window in the tray.
internal static class WindowActivation
{
    private const string Property = "VakaVPN.MainWindow.762CBB51";
    private static readonly uint ShowMessage = RegisterWindowMessage(Property);
    private delegate bool EnumWindow(IntPtr window, IntPtr data);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern uint RegisterWindowMessage(string name);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool SetProp(IntPtr window, string name, IntPtr value);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr GetProp(IntPtr window, string name);
    [DllImport("user32.dll")]
    private static extern bool EnumWindows(EnumWindow callback, IntPtr data);
    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr window, out uint pid);
    [DllImport("user32.dll")]
    private static extern bool AllowSetForegroundWindow(uint pid);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool PostMessage(IntPtr window, uint message, IntPtr wParam, IntPtr lParam);

    internal static void Listen(MainWindow window)
    {
        var source = (HwndSource)System.Windows.PresentationSource.FromVisual(window);
        source.AddHook((IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled) => {
            if (msg == ShowMessage) {
                window.Dispatcher.BeginInvoke(window.RestoreFromTray);
                handled = true;
            }
            return IntPtr.Zero;
        });
        if (ShowMessage == 0 || !SetProp(source.Handle, Property, new IntPtr(1)))
            throw new InvalidOperationException("Window activation is unavailable.");
    }

    internal static bool ShowExisting()
    {
        var deadline = Stopwatch.StartNew();
        do {
            IntPtr target = IntPtr.Zero;
            EnumWindows((window, _) => {
                if (GetProp(window, Property) == IntPtr.Zero) return true;
                target = window;
                return false;
            }, IntPtr.Zero);
            if (target != IntPtr.Zero) {
                GetWindowThreadProcessId(target, out var owner);
                // The new process was launched by the user and can transfer foreground focus.
                AllowSetForegroundWindow(owner);
                if (PostMessage(target, ShowMessage, IntPtr.Zero, IntPtr.Zero)) return true;
            }
            // Two shortcuts can be launched before the first window acquires its handle.
            Thread.Sleep(60);
        } while (deadline.Elapsed < TimeSpan.FromSeconds(6));
        return false;
    }
}
