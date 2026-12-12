using System.ServiceProcess;
using System.Security.Principal;

namespace VakaVPN;

internal static partial class Amnezia
{
    internal static string TrafficService => "VakaTraffic-" + Name;
    internal static bool TrafficActive => IsActive(ServiceStatus(TrafficService));
    private static readonly Lazy<string> TrafficVersion = new(() => {
        using var embedded = EmbeddedEngine("vaka-traffic.exe");
        return Convert.ToHexString(SHA256.HashData(embedded));
    });
    private static string TrafficFolder => Path.Combine(ProgramFiles, "VakaVPN-Traffic-" + TrafficVersion.Value[..16]);
    private static string TrafficDescription => Microsoft.Win32.Registry.GetValue(
        @"HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Services\" + TrafficService, "Description", "") as string ?? "";
    private static string TrafficHome => Path.Combine(Path.GetDirectoryName(Storage())!, Name);

    private static string RequestedFingerprint(string version, string config, TrafficPolicy? p) =>
        !Proxy(version) && p?.Enabled != true ? Fingerprint(config) : "VakaVPN/Traffic/" + TrafficVersion.Value + "/" +
        Convert.ToHexString(SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(new {protocol=version, config, policy=p ?? new TrafficPolicy()}, Vault.Json)));

    private static string InstallTrafficEngine()
    {
        if (!Directory.Exists(TrafficFolder)){
            var stage = Directory.CreateDirectory(Path.Combine(ProgramFiles, "VakaVPN-Stage-" + Guid.NewGuid().ToString("N")));
            try {
                foreach(string file in new[]{"vaka-traffic.exe","wintun.dll"}){
                    using var embedded=EmbeddedEngine(file);
                    using var output=new FileStream(Path.Combine(stage.FullName,file),FileMode.CreateNew);
                    embedded.CopyTo(output);
                }
                try{Directory.Move(stage.FullName,TrafficFolder);}catch(IOException) when(Directory.Exists(TrafficFolder)){}
            }finally{if(Directory.Exists(stage.FullName))Directory.Delete(stage.FullName,true);}
        }
        foreach(string file in new[]{"vaka-traffic.exe","wintun.dll"}){
            var path=Path.Combine(TrafficFolder,file);
            if((File.GetAttributes(TrafficFolder)&FileAttributes.ReparsePoint)!=0 || (File.GetAttributes(path)&FileAttributes.ReparsePoint)!=0)
                throw new IOException("Недопустимый путь движка трафика");
            using var installed=File.OpenRead(path);using var embedded=EmbeddedEngine(file);
            if(!SHA256.HashData(installed).SequenceEqual(SHA256.HashData(embedded)))throw new IOException("Файлы движка трафика повреждены");
        }
        return Path.Combine(TrafficFolder,"vaka-traffic.exe");
    }

    internal sealed record DeviceProbeResult(string Message, bool HttpsVerified = false);

    internal static async Task<DeviceProbeResult> ProbeConnection(string protocol, string config, CancellationToken cancellation = default, IProgress<string>? progress = null)
    {
        var folder = Directory.CreateTempSubdirectory("VakaProbe-");
        try {
            foreach (string file in new[] { "vaka-traffic.exe", "wintun.dll" }) {
                using var embedded = EmbeddedEngine(file);
                using var target = new FileStream(Path.Combine(folder.FullName, file), FileMode.CreateNew);
                await embedded.CopyToAsync(target);
            }
            var options = new ProcessStartInfo(Path.Combine(folder.FullName, "vaka-traffic.exe"), "--probe") {
                WorkingDirectory = folder.FullName, UseShellExecute = false, CreateNoWindow = true,
                RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
                StandardInputEncoding = new UTF8Encoding(false), StandardOutputEncoding = Encoding.UTF8
            };
            using var process = Process.Start(options) ?? throw new IOException("Не удалось запустить проверку");
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            timeout.CancelAfter(TimeSpan.FromSeconds(25));
            var token = timeout.Token;
            try {
                var report = ReadProbeReport(process.StandardOutput, token, progress);
                var errors = process.StandardError.BaseStream.CopyToAsync(Stream.Null, token);
                var input = JsonSerializer.Serialize(new { protocol, config });
                await process.StandardInput.WriteAsync(input.AsMemory(), token).WaitAsync(token);
                process.StandardInput.Close();
                await Task.WhenAll(process.WaitForExitAsync(token), report, errors).WaitAsync(token);
                return process.ExitCode == 0 ? FormatProbeReport(await report) : new("Не удалось запустить проверочный туннель");
            } catch (OperationCanceledException) when (!cancellation.IsCancellationRequested) {
                return new("Истекло время проверки туннеля");
            } finally {
                if (!process.HasExited) { process.Kill(true); await process.WaitForExitAsync(); }
            }
        } finally { folder.Delete(true); }
    }

    private static async Task<string?> ReadProbeReport(StreamReader output, CancellationToken token, IProgress<string>? progress)
    {
        const string prefix = "VAKA_PROBE/1 ";
        string? report = null;
        while (await output.ReadLineAsync(token).ConfigureAwait(false) is string line) {
            const string stage = "VAKA_STAGE/1 ";
            if (progress != null && line.Length <= 4096 && line.StartsWith(stage,StringComparison.Ordinal)) {
                string text = FormatProbeReport(line[stage.Length..]).Message;
                int start = text.IndexOf("\n\n",StringComparison.Ordinal);
                if (start >= 0) progress.Report("Проверяем…" + text[start..]);
            }
            if (line.Length <= 4096 && line.StartsWith(prefix, StringComparison.Ordinal))
                report = line[prefix.Length..];
        }
        return report;
    }

    private sealed record ProbeReport(ProbeTarget[] Targets);
    private sealed record ProbeTarget(string Name, string Tcp, string Tls, string Https, int Status);

    internal static DeviceProbeResult FormatProbeReport(string? json)
    {
        var invalid = new DeviceProbeResult("Не удалось получить результат проверки туннеля");
        if (json == null) return invalid;
        ProbeReport? report;
        try { report = JsonSerializer.Deserialize<ProbeReport>(json, Vault.Json); }
        catch (JsonException) { return invalid; }
        if (report?.Targets is not { Length: 3 } targets) return invalid;

        static string? Mark(string stage) => stage switch { "ok" => "✓", "failed" => "×", "skipped" => "—", "pending" => "◌", _ => null };
        var rows = new StringBuilder();
        bool tunnelPassedData = false, httpsVerified = false;
        foreach (var target in targets) {
            if (target == null || string.IsNullOrWhiteSpace(target.Name) || Mark(target.Tcp) is not string tcp ||
                Mark(target.Tls) is not string tls || Mark(target.Https) is not string https) return invalid;
            tunnelPassedData |= target.Tcp == "ok";
            httpsVerified |= target.Tcp == "ok" && target.Tls == "ok" && target.Https == "ok" && target.Status == 200;
            rows.Append($"\n\n{target.Name}\nTCP {tcp} · TLS {tls} · HTTPS {https}");
            if (target.Status > 0) rows.Append($" ({target.Status})");
        }
        string summary = tunnelPassedData ? "Туннель передал данные"
            : "Ни одно TCP-соединение не установлено. Handshake отдельно не измерен";
        return new(summary + rows.ToString(), httpsVerified);
    }

    private static void ServiceCommand(params string[] args){
        if(Run(Path.Combine(Environment.SystemDirectory,"sc.exe"),false,args)!=0)throw new IOException("Не удалось настроить службу правил трафика");
    }

    private static void ApplyTraffic(string protocol, string config, TrafficPolicy p)
    {
        var exe=InstallTrafficEngine();
        string home=TrafficHome;
        Directory.CreateDirectory(home);
        if((File.GetAttributes(home)&FileAttributes.ReparsePoint)!=0)throw new IOException("Недопустимый каталог профиля трафика");
        string path=Path.Combine(home,"traffic.dpapi"), ack=Path.Combine(home,"applied");
        var old=File.Exists(path)?File.ReadAllBytes(path):null;
        var payload=JsonSerializer.SerializeToUtf8Bytes(new {protocol,config,policy=p},Vault.Json);
        byte[] cipher;
        try{cipher=ProtectedData.Protect(payload,null,DataProtectionScope.LocalMachine);}
        finally{CryptographicOperations.ZeroMemory(payload);}
        string expected=Convert.ToHexString(SHA256.HashData(cipher));
        string image=$"\"{exe}\" {Name}";
        var status=ServiceStatus(TrafficService);
        File.WriteAllBytes(path+".tmp",cipher);File.Move(path+".tmp",path,true);
        try{
            if(status==null){
                ServiceCommand("create",TrafficService,"binPath=",image,"start=","demand");
                var sid=WindowsIdentity.GetCurrent().User!.Value;
                ServiceCommand("sdset",TrafficService,$"D:(A;;GA;;;SY)(A;;GA;;;BA)(A;;CCLCRPWP;;;{sid})");
            }else ServiceCommand("config",TrafficService,"binPath=",image,"start=","demand");
            using var service=new ServiceController(TrafficService);
            if(service.Status==ServiceControllerStatus.Stopped)service.Start();
            else ServiceCommand("control",TrafficService,"paramchange");
            service.WaitForStatus(ServiceControllerStatus.Running,TimeSpan.FromSeconds(20));
            var timeout=Stopwatch.StartNew();
            while(!File.Exists(ack)||!string.Equals(File.ReadAllText(ack).Trim(),expected,StringComparison.OrdinalIgnoreCase)){
                if(timeout.Elapsed>TimeSpan.FromSeconds(12))throw new IOException("Служба не подтвердила применение правил");
                Thread.Sleep(100);
            }
            ServiceCommand("description",TrafficService,RequestedFingerprint(protocol,config,p));
            if(IsActive(ServiceStatus(ServiceName)))StopService();
        }catch{
            if(old!=null){File.WriteAllBytes(path+".tmp",old);File.Move(path+".tmp",path,true);}
            else File.Delete(path);
            if(status==null)RemoveTrafficService();
            throw;
        }
    }

    private static void RemoveTrafficService()
    {
        if(ServiceStatus(TrafficService)==null)return;
        using(var service=new ServiceController(TrafficService)){
            if(service.Status!=ServiceControllerStatus.Stopped){
                service.Stop();service.WaitForStatus(ServiceControllerStatus.Stopped,TimeSpan.FromSeconds(20));
            }
        }
        ServiceCommand("delete",TrafficService);
        string home=TrafficHome;
        if(Directory.Exists(home)&&(File.GetAttributes(home)&FileAttributes.ReparsePoint)==0){
            File.Delete(Path.Combine(home,"traffic.dpapi"));File.Delete(Path.Combine(home,"applied"));
        }
    }
}
