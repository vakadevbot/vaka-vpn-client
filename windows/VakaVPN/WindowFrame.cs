using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;

namespace VakaVPN;

internal static class WindowFrame
{
    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr window, int attribute, ref int value, int size);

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
