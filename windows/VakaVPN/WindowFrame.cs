using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;

namespace VakaVPN;

internal static class WindowFrame
{
    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr window, int attribute, ref int value, int size);

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern void SHChangeNotify(int change, uint flags, string path, IntPtr unused);

    // Updating a portable EXE replaces it in place. Invalidate this one Explorer item.
    internal static void RefreshIcon(string path) => SHChangeNotify(0x00002000, 0x0005, path, IntPtr.Zero);

    internal static void Apply(Window owner)
    {
        if (SystemParameters.HighContrast) return;
        var handle = new WindowInteropHelper(owner).Handle;
        void Set(int attribute, int value) => DwmSetWindowAttribute(handle, attribute, ref value, sizeof(int));
        Set(20, 1);          // Immersive dark mode; keep native snap, resize and system menu.
        Set(34, 0x003C2C34); // Border, caption and text use Windows COLORREF (BGR).
        Set(35, 0x001D1317);
        Set(36, 0x00FAEFF4);
    }
}
