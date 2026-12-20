using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.RegularExpressions;

namespace VakaVPN;

internal static class TunnelInternet
{
    // Bind to the VPN interface as well as its assigned IP. A working physical
    // network must not mask a dead tunnel or trigger a false recovery.
    internal static async Task<bool> Available(Profile profile, CancellationToken token)
    {
        if(Amnezia.TrafficActive){
            var value=Microsoft.Win32.Registry.GetValue(@"HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Services\"+Amnezia.TrafficService,"VerifiedAt",0L);
            return value is long stamp && DateTimeOffset.UtcNow.ToUnixTimeSeconds()-stamp is >=0 and <20;
        }
        var addressLine=Regex.Match(profile.Config,@"(?im)^\s*Address\s*=\s*([\d.]+)/");
        if(!IPAddress.TryParse(addressLine.Groups[1].Value,out var ip))return false;
        var nic=NetworkInterface.GetAllNetworkInterfaces().FirstOrDefault(n=>n.OperationalStatus==OperationalStatus.Up &&
                n.GetIPProperties().UnicastAddresses.Any(a=>a.Address.Equals(ip)));
        if(nic?.GetIPProperties().GetIPv4Properties() is not {} ipv4)return false;
        using var client=new HttpClient(new SocketsHttpHandler{
            AllowAutoRedirect=false, UseProxy=false, UseCookies=false,
            ConnectCallback=async (ctx,ct)=>{
                var sock=new Socket(AddressFamily.InterNetwork,SocketType.Stream,ProtocolType.Tcp);
                try {
                    sock.SetSocketOption(SocketOptionLevel.IP,(SocketOptionName)31,IPAddress.HostToNetworkOrder(ipv4.Index));
                    sock.Bind(new IPEndPoint(ip,0)); await sock.ConnectAsync(ctx.DnsEndPoint,ct);
                    return new NetworkStream(sock,ownsSocket:true);
                }catch{sock.Dispose();throw;}
            }
        }){Timeout=TimeSpan.FromSeconds(3)};
        return await Check(client,token);
    }

    internal static async Task<bool> DirectAvailable()
    {
        // Use the system route. Never force traffic onto a physical adapter.
        using var client = new HttpClient(new HttpClientHandler {
            AllowAutoRedirect = false, UseCookies = false
        }) { Timeout = TimeSpan.FromSeconds(3) };
        return await Check(client, CancellationToken.None);
    }

    private static async Task<bool> Check(HttpClient client, CancellationToken token)
    {
        foreach(var url in new[]{"https://connectivitycheck.gstatic.com/generate_204","https://cp.cloudflare.com/generate_204"}){
            try {using var r=await client.GetAsync(url,HttpCompletionOption.ResponseHeadersRead,token);
                if(r.StatusCode==HttpStatusCode.NoContent)return true;}
            catch(Exception e) when (e is HttpRequestException or OperationCanceledException) {token.ThrowIfCancellationRequested();}
        }
        return false;
    }
}
