using System.IO.Pipes;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace VakaVPN;

internal static class ServiceProbe
{
    internal sealed record Result(int Code,long Milliseconds,string Path);
    private static async Task<string?> Observed(IPEndPoint source,CancellationToken cancel)
    {
        try {
            using var timeout=CancellationTokenSource.CreateLinkedTokenSource(cancel);
            timeout.CancelAfter(600);
            using var pipe=new NamedPipeClientStream(".","VakaProbe-"+Amnezia.Name,PipeDirection.InOut,PipeOptions.Asynchronous,
                System.Security.Principal.TokenImpersonationLevel.Identification);
            await pipe.ConnectAsync(timeout.Token);
            var bytes=Encoding.ASCII.GetBytes(source+"\n");
            await pipe.WriteAsync(bytes, timeout.Token);
            using var reader=new StreamReader(pipe,Encoding.ASCII);
            return await reader.ReadLineAsync(timeout.Token);
        } catch(Exception e) when(e is IOException or OperationCanceledException or UnauthorizedAccessException or TimeoutException){return null;}
    }
    internal static async Task<Result> Run(Uri site,Profile? profile)
    {
        string path="Путь не определён";
        var timer=Stopwatch.StartNew();
        try {
            IPEndPoint? source=null;
            using var handler=new SocketsHttpHandler{
                UseProxy=false,UseCookies=false,AllowAutoRedirect=false,
                ConnectCallback=async(ctx,ct)=>{
                    var socket=new Socket(SocketType.Stream,ProtocolType.Tcp);
                    try {
                        await socket.ConnectAsync(ctx.DnsEndPoint,ct);
                        source=(IPEndPoint)socket.LocalEndPoint!;
                        if(source.Address.IsIPv4MappedToIPv6)source=new IPEndPoint(source.Address.MapToIPv4(),source.Port);
                        return new NetworkStream(socket,ownsSocket:true);
                    }catch{socket.Dispose();throw;}
                },
                PlaintextStreamFilter=async(ctx,ct)=>{
                    if(source is not null){
                        var nic=NetworkInterface.GetAllNetworkInterfaces().FirstOrDefault(n=>n.GetIPProperties().UnicastAddresses.Any(a=>a.Address.Equals(source.Address)));
                        string name=profile?.ConnectionName??profile?.Device??"VakaVPN";
                        if(nic?.Name=="VakaVPN-Traffic"){
                            var outbound=await Observed(source,ct);
                            path=outbound switch{"VPN"=>"С VPN · "+name,"DIRECT"=>"Без VPN",_=>"Путь не подтверждён"};
                        } else if(nic!=null){
                            bool own=string.Equals(nic.Name,Amnezia.Name,StringComparison.OrdinalIgnoreCase);
                            path=own?"С VPN · "+name:
                                nic.NetworkInterfaceType is NetworkInterfaceType.Tunnel or NetworkInterfaceType.Ppp?"С VPN · "+nic.Name:"Без VPN";
                        }
                    }
                    return ctx.PlaintextStream;
                }
            };
            using var client=new HttpClient(handler){Timeout=TimeSpan.FromSeconds(6)};
            using var response=await client.GetAsync(site,HttpCompletionOption.ResponseHeadersRead);
            return new((int)response.StatusCode,timer.ElapsedMilliseconds,path);
        } catch(Exception e) when(e is HttpRequestException or SocketException or OperationCanceledException or IOException or NetworkInformationException) {
            return new(0,timer.ElapsedMilliseconds,path);
        }
    }
}
