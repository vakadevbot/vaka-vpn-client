using System.Net.NetworkInformation;

namespace VakaVPN;

internal sealed class ClientThroughput
{
    internal sealed record Sample(long Rx,long Tx,long At);
    private Sample? previous, reportBase;
    private long connection;
    internal Sample? For(long id)=>connection==id?previous:null;
    internal void Reset(){previous=reportBase=null;}
    internal static Sample? Read(bool split)
    {
        string name=split?"VakaVPN-Traffic":Amnezia.Name;
        var nic=NetworkInterface.GetAllNetworkInterfaces().FirstOrDefault(n=>n.OperationalStatus==OperationalStatus.Up && n.Name.Equals(name,StringComparison.OrdinalIgnoreCase));
        if(nic==null)return null;
        var stats=nic.GetIPStatistics();
        return new Sample(stats.BytesReceived,stats.BytesSent,Environment.TickCount64);
    }
    private static long Rate(long bytes,long elapsed)=>(long)Math.Round(bytes*8000.0/elapsed);
    internal string Observe(Sample sample,Identity identity,Profile profile)
    {
        long id=profile.Connection;
        if(id!=connection || previous==null || sample.At<=previous.At || sample.Rx<previous.Rx || sample.Tx<previous.Tx){
            previous=reportBase=sample;connection=id;return "";
        }
        var rx=Rate(sample.Rx-previous.Rx,sample.At-previous.At);
        var tx=Rate(sample.Tx-previous.Tx,sample.At-previous.At);
        previous=sample;
        if(reportBase!=null && sample.At-reportBase.At>=60_000){
            ClientFeedback.Enqueue(identity,"throughput",new {connection=id,context=profile.DiagnosticContext,occurred=DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
                download_bps=Rate(sample.Rx-reportBase.Rx,sample.At-reportBase.At),upload_bps=Rate(sample.Tx-reportBase.Tx,sample.At-reportBase.At)});
            reportBase=sample;
        }
        return $"↓ {rx/1e6:F2}   ↑ {tx/1e6:F2} Мбит/с";
    }
}
