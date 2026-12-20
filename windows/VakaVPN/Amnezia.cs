using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.ServiceProcess;

namespace VakaVPN;

internal static partial class Amnezia
{
    private sealed record Package(string[] Versions, string Msi, string Sha256);
    private static readonly Package Bundle = ReadBundle();
    internal static string[] Versions => [.. Bundle.Versions, "reality", "xhttp", "trojan", "hysteria2"];
    internal static bool Proxy(string version) => version is "reality" or "trojan" or "hysteria2" or "xhttp";
    internal static string ProtocolName(string version) => version switch {
        "reality" => "VLESS · REALITY / Vision", "xhttp" => "VLESS · XHTTP",
        "trojan" => "Trojan · TLS", "hysteria2" => "Hysteria 2", _ => "AmneziaWG " + version
    };
    internal static (string Version,string Host,int Port) ProxyEndpoint(string config) {
        if (config.Length>8192 || !config.StartsWith('{')) throw new InvalidDataException("Профиль VPN повреждён");
        using var doc=JsonDocument.Parse(config);
        var p=doc.RootElement;
        return (p.GetProperty("protocol").GetString()!,p.GetProperty("server").GetString()!,p.GetProperty("port").GetInt32());
    }
    private static bool UsesTraffic(Saved state) => state.Traffic?.Enabled==true ||
        state.Device?.Envelope is {} envelope && Proxy(Panel.Verify(state.Device,envelope).Protocol);
    private static Package ReadBundle()
    {
        using var file = typeof(Amnezia).Assembly.GetManifestResourceStream("VakaVPN.engine.json")!;
        return JsonSerializer.Deserialize<Package>(file, Vault.Json)!;
    }
    internal static readonly string ProgramFiles = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
    private static readonly string EngineFolder = Path.Combine(ProgramFiles, "VakaVPN-Engine-" + Bundle.Sha256[..16]);
    private static readonly string Engine = Path.Combine(EngineFolder, "amneziawg.exe");
    private static readonly string[] EngineFiles = ["amneziawg.exe", "wintun.dll"];
    internal static bool EngineInstalled => EngineFiles.All(name => File.Exists(Path.Combine(EngineFolder, name)));
    internal static string Name => "VakaVPN-" + Convert.ToHexString(SHA256.HashData(
        Encoding.ASCII.GetBytes(WindowsIdentity.GetCurrent().User!.Value)))[..12];
    private static string ServiceName => "AmneziaWGTunnel$" + Name;
    private static readonly HashSet<string> InterfaceFields = new(StringComparer.OrdinalIgnoreCase)
    {
        "Address", "PrivateKey", "DNS", "MTU", "ListenPort", "Jc", "Jmin", "Jmax", "S1", "S2", "S3", "S4",
        "H1", "H2", "H3", "H4", "I1", "I2", "I3", "I4", "I5", "HeaderProtectionKey",
        "ContentPaddingAddition", "RekeyAfterTime", "RekeyTimeout", "RejectAfterTime", "KeepaliveTimeout",
        "MaxHandshakeAttempts", "RandomTrailers", "DisableCookies"
    };
    private static readonly HashSet<string> PeerFields = new(StringComparer.OrdinalIgnoreCase)
        { "PublicKey", "PresharedKey", "Endpoint", "AllowedIPs", "PersistentKeepalive" };

    internal static void Validate(string config) {
        if(config.StartsWith('{')) throw new InvalidDataException("Ожидается профиль AmneziaWG");
        _ = ForEntry(config, null);
    }
    internal static string ForEntry(string config, string? endpoint)
    {
        if (endpoint == null && config.StartsWith('{') && Proxy(ProxyEndpoint(config).Version)) return config;
        if (config.Length > 131072) throw new InvalidDataException("Профиль слишком большой.");
        if (endpoint != null && (!Uri.TryCreate("udp://" + endpoint, UriKind.Absolute, out var u) ||
            u.Port is < 1 or > 65535 || u.HostNameType == UriHostNameType.Unknown || u.UserInfo.Length != 0 ||
            endpoint.Any(c => char.IsWhiteSpace(c) || char.IsControl(c) || "/?#@\\".Contains(c))))
            throw new InvalidDataException("Неверный резервный адрес.");
        string section = "";
        bool hasEndpoint = false;
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var output = new StringBuilder();
        foreach (var raw in config.Replace("\r\n","\n").Split('\n'))
        {
            string line = raw.Trim();
            if (line.Length == 0) continue;
            if (line.Any(char.IsControl)) throw new InvalidDataException("Недопустимый символ в профиле.");
            if ((line == "[Interface]" && section == "") || (line == "[Peer]" && section == "[Interface]"))
            {
                section = line;
                output.AppendLine(line);
                continue;
            }
            int split = line.IndexOf('=');
            if (split < 1 || section == "") throw new InvalidDataException("Неизвестный раздел конфигурации.");
            string key = line[..split].Trim(), value = line[(split+1)..].Trim();
            if (!(section == "[Peer]" ? PeerFields : InterfaceFields).Contains(key) || !seen.Add(section + key) || value.Length == 0)
                throw new InvalidDataException("Недопустимое поле конфигурации.");
            if (key.Equals("Endpoint", StringComparison.OrdinalIgnoreCase))
            {
                hasEndpoint = true;
                value = endpoint ?? value;
            }
            output.AppendLine(key + " = " + value);
        }
        if (!hasEndpoint || !seen.Contains("[Interface]PrivateKey") || !seen.Contains("[Peer]PublicKey"))
            throw new InvalidDataException("Профиль неполный.");
        return output.ToString();
    }

    internal static ServiceControllerStatus? Status() {
        var traffic=ServiceStatus(TrafficService);
        if(IsActive(traffic))return traffic;
        var legacy=ServiceStatus(ServiceName);
        return IsActive(legacy)?legacy:traffic??legacy;
    }

    private static ServiceControllerStatus? ServiceStatus(string name)
    {
        using var service = new ServiceController(name);
        try { return service.Status; }
        catch (InvalidOperationException e) when (e.InnerException is Win32Exception { NativeErrorCode: 1060 }) { return null; }
    }

    private static int Run(string exe, bool elevate, params string[] args)
    {
        var info = new ProcessStartInfo(exe) { UseShellExecute = elevate, CreateNoWindow = !elevate };
        if (elevate) info.Verb = "runas";
        foreach (string a in args) info.ArgumentList.Add(a);
        using var p = Process.Start(info) ?? throw new IOException("Не удалось запустить процесс.");
        p.WaitForExit();
        return p.ExitCode;
    }

    private static Stream EmbeddedEngine(string name) =>
        typeof(Amnezia).Assembly.GetManifestResourceStream("VakaVPN.engine." + name)
            ?? throw new InvalidDataException("В сборке отсутствует файл движка.");

    private static void VerifyEngine()
    {
        if ((File.GetAttributes(EngineFolder) & FileAttributes.ReparsePoint) != 0)
            throw new IOException("Недопустимый каталог движка VakaVPN.");
        foreach (var name in EngineFiles) {
            var path = Path.Combine(EngineFolder, name);
            if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0)
                throw new IOException("Недопустимый файл движка VakaVPN.");
            using var installed = File.OpenRead(path);
            using var embedded = EmbeddedEngine(name);
            if (!SHA256.HashData(installed).SequenceEqual(SHA256.HashData(embedded)))
                throw new InvalidDataException("Проверка файлов движка VakaVPN не прошла.");
        }
    }

    internal static void InstallBundledEngine()
    {
        if (!Directory.Exists(EngineFolder)) {
            var stage = new DirectoryInfo(Path.Combine(ProgramFiles, "VakaVPN-Stage-" + Guid.NewGuid().ToString("N")));
            stage.Create();
            try {
                foreach (var name in EngineFiles) {
                    using var input = EmbeddedEngine(name);
                    using var output = new FileStream(Path.Combine(stage.FullName, name), FileMode.CreateNew);
                    input.CopyTo(output);
                }
                try { Directory.Move(stage.FullName, EngineFolder); }
                catch (IOException) when (Directory.Exists(EngineFolder)) { /* Another install finished first. */ }
            }
            finally { if (Directory.Exists(stage.FullName)) Directory.Delete(stage.FullName, true); }
        }
        VerifyEngine();
    }

    internal static bool IsActive(ServiceControllerStatus? status) =>
        status.HasValue && status != ServiceControllerStatus.Stopped;

    private static string Fingerprint(string config) =>
        $"VakaVPN/{Bundle.Sha256}/{Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(config)))}";

    private static string? PreparedProfile => Microsoft.Win32.Registry.GetValue(
        @"HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Services\" + ServiceName, "Description", null) as string;

    internal static int? PreparedEntryIndex(Profile profile)
    {
        var policy=Vault.Read().Traffic;
        var prepared=Proxy(profile.Protocol) || policy?.Enabled==true ? TrafficDescription : PreparedProfile;
        for (int i=0;i<=profile.Relays.Length;i++) {
            var conf=ForEntry(profile.Config,i==0?null:profile.Relays[i-1]);
            if (RequestedFingerprint(profile.Protocol,conf,policy)==prepared) return i;
        }
        return null;
    }

    private static string SignedConfiguration(int index)
    {
        var device = Vault.Read().Device ?? throw new InvalidDataException("Устройство не привязано.");
        var profile = Panel.Verify(device, device.Envelope ?? throw new InvalidDataException());
        if (index < 0 || index > profile.Relays.Length) throw new InvalidDataException("Нет такого входа.");
        return ForEntry(profile.Config, index == 0 ? null : profile.Relays[index - 1]);
    }

    // Only the administrator-prepared configuration can be reused by an unelevated caller.
    internal static void SwitchPrepared(bool start)
    {
        string name = (start ? UsesTraffic(Vault.Read()) : IsActive(ServiceStatus(TrafficService))) ? TrafficService : ServiceName;
        using var service = new ServiceController(name);
        var target = start ? ServiceControllerStatus.Running : ServiceControllerStatus.Stopped;
        if (service.Status == target) return;
        if (start) {
            if (service.Status != ServiceControllerStatus.StartPending) service.Start();
        } else if (service.Status != ServiceControllerStatus.StopPending) {
            // SCM cannot accept a stop control while the driver is still starting.
            var deadline = Environment.TickCount64 + 20000;
            while (service.Status == ServiceControllerStatus.StartPending) {
                if (Environment.TickCount64 >= deadline)
                    throw new IOException("Служба VPN ещё запускается. Повторите отключение.");
                Thread.Sleep(100);
                service.Refresh();
            }
            if (service.Status is not (ServiceControllerStatus.Stopped or ServiceControllerStatus.StopPending))
                service.Stop(false);
        }
        service.WaitForStatus(target, TimeSpan.FromSeconds(20));
    }

    internal static void Request(string action, int index = 0)
    {
        if (action == "--disconnect" && IsActive(ServiceStatus(TrafficService))) {
            SwitchPrepared(false);
            if (!IsActive(ServiceStatus(ServiceName))) return;
        }
        var state = action == "--connect" ? Vault.Read() : null;
        if(state != null && UsesTraffic(state) && state.Device?.Envelope is {} envelope) {
            var profile=Panel.Verify(state.Device,envelope);
            if(TrafficDescription==RequestedFingerprint(profile.Protocol,SignedConfiguration(index),state.Traffic) && !IsActive(ServiceStatus(ServiceName))){
                SwitchPrepared(true);return;
            }
        }
        string? prepared = PreparedProfile;
        if (state != null && !UsesTraffic(state) && !IsActive(ServiceStatus(TrafficService)) && EngineInstalled && prepared == Fingerprint(SignedConfiguration(index))) {
            SwitchPrepared(true);
            return;
        }
        if (action == "--disconnect" && prepared?.StartsWith("VakaVPN/", StringComparison.Ordinal) == true) {
            SwitchPrepared(false);
            return;
        }
        if (action == "--forget" && prepared?.StartsWith("VakaVPN/", StringComparison.Ordinal) == true)
            SwitchPrepared(false);
        // An older installation is removed with consent. A new prepared tunnel survives ordinary stops.
        int result = Run(Environment.ProcessPath!, true, action, index.ToString(), WindowsIdentity.GetCurrent().User!.Value);
        if (result != 0) throw new IOException("Windows не применила изменение. Проверьте права администратора и движок.");
    }

    internal static void Privileged(string[] args)
    {
        if (args.Length != 3 || args[2] != WindowsIdentity.GetCurrent().User!.Value ||
            !new WindowsPrincipal(WindowsIdentity.GetCurrent()).IsInRole(WindowsBuiltInRole.Administrator))
            throw new UnauthorizedAccessException("Подтвердите действие под той же учётной записью Windows.");
        if (args[0] == "--install-engine") { InstallBundledEngine(); return; }
        if (args[0] is "--disconnect" or "--forget") { Disconnect(); return; }
        if (args[0] != "--connect" || !int.TryParse(args[1], out int index)) throw new InvalidDataException();
        var config = SignedConfiguration(index);
        var state=Vault.Read();
        if(UsesTraffic(state) && state.Device?.Envelope is {} envelope){
            var profile=Panel.Verify(state.Device,envelope);
            ApplyTraffic(profile.Protocol,config,state.Traffic ?? new TrafficPolicy());
        }else{
            InstallBundledEngine();
            Apply(config);
            RemoveTrafficService();
        }
    }

    private static string Storage()
    {
        var dir = new DirectoryInfo(Path.Combine(ProgramFiles, "VakaVPN-Tunnels"));
        if ((Directory.Exists(dir.FullName) && (dir.Attributes & FileAttributes.ReparsePoint) != 0))
            throw new IOException("Недопустимый путь профиля.");
        var acl = new DirectorySecurity();
        acl.SetAccessRuleProtection(true, false);
        foreach (var sid in new[] {WellKnownSidType.BuiltinAdministratorsSid, WellKnownSidType.LocalSystemSid})
            acl.AddAccessRule(new FileSystemAccessRule(new SecurityIdentifier(sid, null), FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
        if (!dir.Exists) dir.Create(acl); else dir.SetAccessControl(acl);
        return Path.Combine(dir.FullName, Name + ".conf.dpapi");
    }

    private static void StopService()
    {
        if (ServiceStatus(ServiceName) == null) return;
        InstallBundledEngine(); // Also handles tunnels created by an earlier release of VakaVPN.
        if (Run(Engine, false, "/uninstalltunnelservice", Name) != 0) throw new IOException("Не удалось отключить тоннель.");
        for (int i = 0; i < 50 && ServiceStatus(ServiceName) != null; i++) Thread.Sleep(100);
        if (ServiceStatus(ServiceName) != null) throw new IOException("Служба ещё завершает работу.");
    }

    internal static void Disconnect()
    {
        RemoveTrafficService();
        StopService();
        File.Delete(Storage());
    }

    private static void Start(string path, string? fingerprint)
    {
        if (Run(Engine, false, "/installtunnelservice", path) != 0) throw new IOException("Не удалось создать тоннель.");
        using var s = new ServiceController(ServiceName);
        s.WaitForStatus(ServiceControllerStatus.Running, TimeSpan.FromSeconds(15));
        if (fingerprint == null) return;
        var sc = Path.Combine(Environment.SystemDirectory, "sc.exe");
        var sid = WindowsIdentity.GetCurrent().User!.Value;
        // The owner can query, start and stop this service. Only SYSTEM and administrators can
        // change its configuration, executable, security descriptor or encrypted profile file.
        string dacl = $"D:(A;;GA;;;SY)(A;;GA;;;BA)(A;;CCLCRPWP;;;{sid})";
        if (Run(sc, false, "config", ServiceName, "start=", "demand") != 0 ||
            Run(sc, false, "sdset", ServiceName, dacl) != 0 ||
            Run(sc, false, "description", ServiceName, fingerprint) != 0)
            throw new IOException("Не удалось настроить управление службой VakaVPN.");
    }

    internal static void Apply(string config)
    {
        Validate(config);
        VerifyEngine();
        string path = Storage(), draft = Path.Combine(Path.GetDirectoryName(path)!, Path.GetRandomFileName());
        var previous = File.Exists(path) ? File.ReadAllBytes(path) : null;
        var previousId = PreparedProfile;
        bool running = Status() == ServiceControllerStatus.Running;
        try
        {
            File.WriteAllBytes(draft, EncryptTunnel(config));
            StopService();
            File.Move(draft, path, true);
            try { Start(path, Fingerprint(config)); }
            catch
            {
                StopService();
                if (previous != null) {
                    File.WriteAllBytes(path, previous);
                    if (running) Start(path, previousId);
                }
                else File.Delete(path);
                throw;
            }
        }
        finally { File.Delete(draft); }
    }

    [StructLayout(LayoutKind.Sequential)] private struct Blob { public int Size; public IntPtr Data; }
    [DllImport("crypt32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
    private static extern bool CryptProtectData(ref Blob input, string description, IntPtr entropy, IntPtr reserved, IntPtr prompt, uint flags, out Blob output);
    [DllImport("kernel32.dll")] private static extern IntPtr LocalFree(IntPtr ptr);
    private static byte[] EncryptTunnel(string value)
    {
        byte[] raw = Encoding.UTF8.GetBytes(value);
        var pin = GCHandle.Alloc(raw, GCHandleType.Pinned);
        try
        {
            var input = new Blob { Size = raw.Length, Data = pin.AddrOfPinnedObject() };
            // The upstream LocalSystem tunnel checks the DPAPI description against its service name.
            if (!CryptProtectData(ref input, Name, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, 5, out var result))
                throw new Win32Exception(Marshal.GetLastWin32Error());
            try { var encrypted = new byte[result.Size]; Marshal.Copy(result.Data, encrypted, 0, result.Size); return encrypted; }
            finally { LocalFree(result.Data); }
        }
        finally { CryptographicOperations.ZeroMemory(raw); pin.Free(); }
    }
}
