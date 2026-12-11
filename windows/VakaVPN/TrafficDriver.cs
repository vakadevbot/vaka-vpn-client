using System.ServiceProcess;
using System.Security.Principal;
using System.ComponentModel;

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
        p?.Enabled != true ? Fingerprint(config) : "VakaVPN/Traffic/" + TrafficVersion.Value + "/" +
        Convert.ToHexString(SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(new {protocol=version, config, policy=p}, Vault.Json)));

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

    internal static async Task<string> ProbeConnection(string protocol, string config)
    {
        var folder = Directory.CreateTempSubdirectory("VakaProbe-");
        try {
            foreach (string file in new[] { "vaka-traffic.exe", "wintun.dll" }) {
                using var embedded = EmbeddedEngine(file);
                using var target = new FileStream(Path.Combine(folder.FullName, file), FileMode.CreateNew);
                await embedded.CopyToAsync(target);
            }
            var options = new ProcessStartInfo(Path.Combine(folder.FullName, "vaka-traffic.exe"), "--probe") {
                WorkingDirectory = folder.FullName, RedirectStandardInput = true, UseShellExecute = false, CreateNoWindow = true,
                StandardInputEncoding = new UTF8Encoding(false)
            };
            using var process = Process.Start(options) ?? throw new IOException("Не удалось запустить проверку");
            try {
                await process.StandardInput.WriteAsync(JsonSerializer.Serialize(new { protocol, config }));
                process.StandardInput.Close();
                using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(24));
                await process.WaitForExitAsync(timeout.Token);
                return process.ExitCode switch {
                    0 => "Интернет через это подключение доступен · HTTPS",
                    1 => "Не получен ответ HTTPS через это подключение",
                    _ => "Не удалось запустить проверочный туннель"
                };
            } catch (OperationCanceledException) {
                return "Истекло время проверки туннеля";
            } finally {
                if (!process.HasExited) { process.Kill(true); await process.WaitForExitAsync(); }
            }
        } finally { folder.Delete(true); }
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
