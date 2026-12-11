using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;

namespace VakaVPN;

// Grants only unlock the connection in the network where this process verified it.
internal sealed class DeviceProbeSchedule
{
    private readonly Dictionary<(string Binding, long Id, string Network), DateTimeOffset> attempts = new();
    private readonly Dictionary<(string Binding, long Id), (long End, DateTimeOffset Checked)> grants = new();
    internal string Network { get; private set; } = "";

    internal bool ChangeNetwork(string network)
    {
        if (network == Network) return false;
        Network = network;
        grants.Clear();
        return true;
    }

    internal bool Start(string binding, long id, DateTimeOffset now, bool manual)
    {
        foreach (var old in attempts.Where(x => x.Value <= now).Select(x => x.Key).ToArray()) attempts.Remove(old);
        var key = (binding, id, Network);
        if (!manual && (Network.Length == 0 || attempts.ContainsKey(key))) return false;
        attempts[key] = now.AddMinutes(15);
        return true;
    }

    internal void Verified(string binding, long id, long end, DateTimeOffset now) =>
        grants[(binding, id)] = (end, now);

    internal DateTimeOffset? Checked(string binding, Panel.ConnectionItem row, DateTimeOffset now)
    {
        return row.ProbeExpiresAt is long end && grants.TryGetValue((binding, row.Id), out var grant)
            && now.ToUnixTimeSeconds() < Math.Min(end, grant.End) ? grant.Checked : null;
    }

    // Network List Manager distinguishes Wi-Fi networks which reuse the same
    // gateway and host address. Network IDs stay local to the scheduler.
    private static string ConnectedProfileIds()
    {
        object? manager = null, connected = null;
        try {
            var type = Type.GetTypeFromCLSID(new Guid("DCB00C01-570F-4A9B-8D69-199FDBA5723B"))!;
            manager = Activator.CreateInstance(type);
            connected = ((dynamic)manager!).GetNetworks(1);
            var ids = new List<string>();
            foreach (object network in (System.Collections.IEnumerable)connected!) {
                try { ids.Add(((Guid)((dynamic)network).GetNetworkId()).ToString("N")); }
                finally { Marshal.ReleaseComObject(network); }
            }
            return string.Join(",", ids.Order());
        } catch (Exception ex) when (ex is COMException or InvalidCastException or UnauthorizedAccessException
            or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException) {
            return "";
        } finally {
            if (connected != null && Marshal.IsComObject(connected)) Marshal.ReleaseComObject(connected);
            if (manager != null && Marshal.IsComObject(manager)) Marshal.ReleaseComObject(manager);
        }
    }

    internal static string CurrentNetwork()
    {
        try {
            var networks = NetworkInterface.GetAllNetworkInterfaces()
                .Where(n => n.OperationalStatus == OperationalStatus.Up && n.NetworkInterfaceType != NetworkInterfaceType.Loopback)
                .Select(n => (n.Id, Props: n.GetIPProperties())).Where(n => n.Props.GatewayAddresses.Count > 0)
                .Select(n => string.Join("/", n.Id, string.Join(",", n.Props.GatewayAddresses.Select(g => g.Address.ToString()).Order()),
                    string.Join(",", n.Props.UnicastAddresses.Where(a => a.Address.AddressFamily == AddressFamily.InterNetwork)
                        .Select(a => a.Address.ToString()).Order()))).Order();
            var routes = string.Join("|", networks);
            return routes.Length == 0 ? "" : routes + "|" + ConnectedProfileIds();
        } catch (NetworkInformationException) { return ""; }
    }
}
