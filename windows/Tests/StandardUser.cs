using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.Principal;
using Microsoft.Win32.SafeHandles;

internal static class StandardUser
{
    [StructLayout(LayoutKind.Sequential)]
    private struct SidAttributes { public IntPtr Sid; public uint Attributes; }
    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool CreateRestrictedToken(SafeAccessTokenHandle source, uint flags,
        uint disabledSidCount, ref SidAttributes disabledSid, uint deletedCount, IntPtr deleted,
        uint restrictedCount, IntPtr restricted, out SafeAccessTokenHandle token);

    internal static void Run(Action operation)
    {
        using var owner = WindowsIdentity.GetCurrent(TokenAccessLevels.Duplicate | TokenAccessLevels.Query);
        var admin = new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null);
        var bytes = new byte[admin.BinaryLength];
        admin.GetBinaryForm(bytes, 0);
        var buffer = GCHandle.Alloc(bytes, GCHandleType.Pinned);
        try {
            var denyAdmin = new SidAttributes { Sid = buffer.AddrOfPinnedObject() };
            if (!CreateRestrictedToken(owner.AccessToken, 1, 1, ref denyAdmin, 0, IntPtr.Zero,
                    0, IntPtr.Zero, out var token))
                throw new Win32Exception(Marshal.GetLastWin32Error());
            using (token) WindowsIdentity.RunImpersonated(token, () => {
                if (new WindowsPrincipal(WindowsIdentity.GetCurrent()).IsInRole(WindowsBuiltInRole.Administrator))
                    throw new Exception("Test requires a non-administrative token.");
                operation();
            });
        } finally { buffer.Free(); }
    }
}
