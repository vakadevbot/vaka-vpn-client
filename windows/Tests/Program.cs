using System.IO;
using System.Security.Cryptography;
using System.ServiceProcess;
using System.Text;
using System.Text.Json;
using VakaVPN;

static void Require(bool value, string name) { if (!value) throw new Exception(name); }
static void Reject(Action action) {
    try { action(); } catch (Exception e) when (e is CryptographicException or InvalidDataException) { return; }
    throw new Exception("Invalid input accepted.");
}
static string B64(byte[] data) => Convert.ToBase64String(data);
static string Key() => B64(RandomNumberGenerator.GetBytes(32));
const string mixedProbe = """
    {"targets":[
      {"name":"Cloudflare","tcp":"ok","tls":"ok","https":"ok","status":200},
      {"name":"Google","tcp":"ok","tls":"ok","https":"failed","status":503},
      {"name":"Quad9","tcp":"failed","tls":"skipped","https":"skipped","status":0}
    ]}
    """;
Require(Amnezia.FormatProbeReport(mixedProbe).Message == "Туннель передал данные" +
    "\n\nCloudflare\nTCP ✓ · TLS ✓ · HTTPS ✓ (200)" +
    "\n\nGoogle\nTCP ✓ · TLS ✓ · HTTPS × (503)" +
    "\n\nQuad9\nTCP × · TLS — · HTTPS —", "Independent destinations retain their TCP, TLS and HTTPS results");
Require(Amnezia.FormatProbeReport("""{"targets":[]}""").Message == "Не удалось получить результат проверки туннеля",
    "An incomplete report is a diagnostic error");
Require(Amnezia.FormatProbeReport(mixedProbe).HttpsVerified &&
    !Amnezia.FormatProbeReport(mixedProbe.Replace("200", "505")).HttpsVerified &&
    !Amnezia.FormatProbeReport(mixedProbe.Replace("\"tls\":\"ok\"", "\"tls\":\"failed\"")).HttpsVerified,
    "Only a verified TLS and successful HTTP response can confirm access");
Require(DeviceProbeSchedule.CurrentNetwork() != null, "Network identification tolerates unavailable Windows network services");
var schedule = new DeviceProbeSchedule();
var probeNow = DateTimeOffset.UtcNow;
var conditional = new Panel.ConnectionItem(7,"UPC","Active","3.1", Available:true,
    ProbeAvailable:true, ProbeConfirmable:true, ProbeExpiresAt:probeNow.AddMinutes(10).ToUnixTimeSeconds());
Require(schedule.ChangeNetwork("wifi") && schedule.Start("device", 7, probeNow, false) &&
    !schedule.Start("device", 7, probeNow.AddMinutes(14), false) &&
    schedule.Start("device", 7, probeNow.AddMinutes(15), false), "Automatic probes respect a per-network cooldown");
Require(schedule.Start("device", 7, probeNow.AddMinutes(16), true), "Manual checks bypass cooldown");
schedule.Verified("device", 7, conditional.ProbeExpiresAt!.Value, probeNow);
Require(schedule.Checked("device", conditional, probeNow) != null &&
    schedule.Checked("other", conditional, probeNow) == null &&
    schedule.Checked("device", conditional, probeNow.AddMinutes(10)) == null, "Grant is scoped and expires");
Require(schedule.ChangeNetwork("mobile") && schedule.Checked("device", conditional, probeNow) == null &&
    schedule.Start("device", 7, probeNow, false), "A new network requires an independent test");
var eastern = TimeZoneInfo.FindSystemTimeZoneById("Eastern Standard Time");
Require(ClientJournal.LocalTime("2026-03-08T06:59:00Z", eastern)?.ToString("HH:mm zzz") == "01:59 -05:00" &&
    ClientJournal.LocalTime("2026-03-08T07:01:00Z", eastern)?.ToString("HH:mm zzz") == "03:01 -04:00",
    "Archived UTC records use the device timezone including historical DST");
var d = Panel.NewDevice("Office", "https://127.0.0.1:1/");
Require(d.Challenge.Length == 64 && !Panel.Pairing(d).AbsoluteUri.Contains(d.Secret), "Pairing secret");
string conf = $"[Interface]\nPrivateKey = {Key()}\nAddress = 192.0.2.200/32\n[Peer]\nPublicKey = {Key()}\nAllowedIPs = 192.0.2.201/32\nEndpoint = 127.0.0.1:51892";
using var signer = ECDsa.Create(ECCurve.NamedCurves.nistP256);
var p = new Profile(1,"amneziawg-conf","3.1",d.Challenge,1234,"Ada","Office",conf,["127.0.0.1:51893"]);
var selectedPath = CheckPath.From(p with { Connection = 7 }, null);
Require(selectedPath != CheckPath.From(p with { Connection = 8 }, null), "Selection invalidates service checks");
Require(selectedPath != CheckPath.From(p with { Connection = 7 }, new TunnelSession(d.Challenge,7,DateTimeOffset.UtcNow)), "Tunnel invalidates service checks");
Require(selectedPath == CheckPath.From(p with { Connection = 7, Issued = 2000 }, null), "Profile refresh retains service checks");
var template = new TrafficPolicy("Работа", "work", Sites: ["*.ru"]);
var defaults = p with { DefaultTrafficPreset = "work", TrafficPresets = [template] };
var onlyKill = new Saved(new Channel(1, d.Origin), Traffic: new TrafficPolicy(KillSwitch: true));
var cachedView = new Panel.Workspace(1,"Test",null,null,[],null,false,false, Services:[new("Example","https://example.org")]);
var withScreens = onlyKill with { Screens = new ScreenCache(d.Challenge,d.Origin,cachedView,DateTimeOffset.UtcNow) };
var loadedScreens = JsonSerializer.Deserialize<Saved>(JsonSerializer.Serialize(withScreens,Vault.Json),Vault.Json)?.Screens;
Require(loadedScreens?.View.Services?[0].Name=="Example" && loadedScreens.View.Connections?.Length==0,"Offline screens round trip");
var inherited = onlyKill.WithTrafficDefault(defaults);
Require(inherited.Traffic is { Split:true, KillSwitch:true, Id:"work" }, "Apply default while keeping Kill Switch");
Require(inherited.WithTrafficDefault(p).Traffic is { Split:false, KillSwitch:true }, "Clear retired default");
Require(ReferenceEquals(inherited,inherited.WithTrafficDefault(defaults)), "Unchanged default does not reconnect");
var linked = inherited with { CustomTraffic = true, TrafficSource = Saved.Source(inherited.Traffic!, defaults) };
var changedRules = defaults with { TrafficPresets = [template with { Sites = ["example.org"] }] };
Require(linked.WithTrafficDefault(changedRules).Traffic?.Sites?[0] == "example.org", "Follow changes to explicitly selected cloud rules");
Require(Saved.Source(linked.Traffic!,changedRules) == "local","Preserve edited rules with same ID");
var manual = inherited with { Traffic = new TrafficPolicy(), CustomTraffic = true };
Require(ReferenceEquals(manual,manual.WithTrafficDefault(defaults)), "Respect explicitly empty rules");
foreach (var access in new[]{"read","hidden"}) {
    var enforced=manual.WithTrafficDefault(changedRules with {TrafficAccess=access});
    Require(!enforced.OwnsTraffic && enforced.Traffic?.Sites?[0]=="example.org","Managed access applies only the default");
}
var content = JsonSerializer.SerializeToUtf8Bytes(p,Vault.Json);
var env = new Envelope(B64(signer.ExportSubjectPublicKeyInfo()),B64(content),B64(signer.SignData(content, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence)));
Require(Panel.Verify(d,env).Device == "Office","Signed profile");
foreach(var proto in new[]{"xhttp","reality","trojan","hysteria2"}) {
    var raw=JsonSerializer.Serialize(new{protocol=proto,server="localhost",port=443});
    var mobile=p with {Format="vaka-proxy-v1",Protocol=proto,Config=raw,Relays=[]};
    var proxyBytes=JsonSerializer.SerializeToUtf8Bytes(mobile,Vault.Json);
    var signed=new Envelope(env.Key,B64(proxyBytes),B64(signer.SignData(proxyBytes,HashAlgorithmName.SHA256,DSASignatureFormat.Rfc3279DerSequence)));
    Require(Panel.Verify(d,signed).Protocol==proto && Amnezia.ForEntry(raw,null)==raw,"Signed native "+proto);
}
var catalog = new Catalog("preset-catalog", d.Challenge, "fresh", 17, true,
    [new("nl", "Нидерланды", ["RU", "NL"], "3.1", false)]);
var catalogBytes = JsonSerializer.SerializeToUtf8Bytes(catalog, Vault.Json);
var receipt = new Envelope(env.Key, B64(catalogBytes), B64(signer.SignData(catalogBytes,
    HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence)));
var bound = d with { Envelope = env };
var current = p with { Connection = 17 };
Require(Panel.VerifyCatalog(bound, current, receipt, "fresh").Presets.Single().Name == "Нидерланды", "Signed catalog");
Reject(() => Panel.VerifyCatalog(bound, current, receipt, "different"));
Reject(() => Panel.VerifyCatalog(bound, current with { Connection = 18 }, receipt, "fresh"));
var withPresets = current with { CanSwitch = true, Presets = catalog.Presets };
var full = JsonSerializer.SerializeToUtf8Bytes(withPresets, Vault.Json);
var signedFull = new Envelope(env.Key, B64(full),
    B64(signer.SignData(full, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence)));
Require(Panel.AcceptProfile(bound,current,signedFull).Envelope == signedFull, "Inline route profile accepted");
Reject(() => Panel.AcceptProfile(bound,current with { Issued=current.Issued+1 },signedFull));
var localIdentity = Panel.AcceptProfile(bound,current,signedFull);
Require(Panel.CachedSelection(localIdentity, 17, current.Issued+1)?.PendingSelection == 17, "Local selection");
Require(Panel.CachedSelection(localIdentity, 17, current.Issued+90000) == null, "Reject stale profile");
Require(Panel.CachedSelection(localIdentity, 18, current.Issued) == null, "Reject missing profile");
Require(Panel.CachedSelection(localIdentity with { ProfileSignatures = new() { [17]=env.Signature } }, 17, current.Issued) == null, "Reject wrong signature");
Require(Panel.Verify(bound, signedFull).CanSwitch, "Full profile can select presets");
Reject(() => Panel.Verify(d with { Secret = new string('0',64) },env));
Reject(() => Amnezia.Validate(conf.Replace("Address =", "PreUp =")));
Reject(() => Amnezia.ForEntry(conf,"good.example:443\nBad = value"));
Require(Amnezia.ForEntry(conf,p.Relays[0]).Contains("Endpoint = 127.0.0.1:51893"), "Reserve endpoint");
byte[] sealedData = ProtectedData.Protect(content,null,DataProtectionScope.CurrentUser);
Require(ProtectedData.Unprotect(sealedData,null,DataProtectionScope.CurrentUser).SequenceEqual(content),"DPAPI");
Require(Updates.IsNewer("v0.1.15",new Version(0,1,14,0)) && !Updates.IsNewer("v0.1.14",new Version(0,1,14,0))
    && !Updates.IsNewer("v0.1.9",new Version(0,1,14,0)) && !Updates.IsNewer("https://example.com",new Version(0,1,14,0)), "Panel release comparison");
using var rsa = RSA.Create(3072);
foreach (bool autoConnect in new[] { false, true }) {
    Require(!MainWindow.ShouldConnectOnLaunch(true, autoConnect, null), "An update must preserve VPN off");
    Require(MainWindow.ShouldConnectOnLaunch(true, autoConnect, "0.0.0"), "Resume an active VPN after update");
    Require(MainWindow.ShouldConnectOnLaunch(false, autoConnect, null)==autoConnect, "Normal launch uses preference");
}
Require(MainWindow.ResumeMarker(false, System.ServiceProcess.ServiceControllerStatus.Stopped)==null &&
    MainWindow.ResumeMarker(false, System.ServiceProcess.ServiceControllerStatus.StopPending)==null &&
    MainWindow.ResumeMarker(true, System.ServiceProcess.ServiceControllerStatus.Running)==null &&
    MainWindow.ResumeMarker(false, System.ServiceProcess.ServiceControllerStatus.Running)!=null,
    "Update must respect stopped and disconnecting tunnels");
var meta = new WindowsAsset("VakaVPN-Windows-x64","0.1.3",Updates.AssetName,12,new string('0',64));
var bytes = JsonSerializer.SerializeToUtf8Bytes(meta,Vault.Json);
var proof = new UpdateProof(B64(bytes),B64(rsa.SignData(bytes,HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1)));
Require(Updates.Authenticate(proof,rsa)==meta,"Trusted update");
Reject(() => Updates.Authenticate(proof with { Payload=B64(Encoding.UTF8.GetBytes("{}")) },rsa));
string sample = Path.GetTempFileName();
try { File.WriteAllBytes(sample,new byte[12]); Reject(() => Updates.VerifyFile(sample,meta)); }
finally { File.Delete(sample); }
if (args.Contains("--pairing-ui")) PairingUiTest.Run(d with { Envelope = signedFull });
if (args.Contains("--driver")) {
    string offlineProfile = conf.Replace("[Peer]", "DNS = 192.0.2.201\n[Peer]");
    var offlineProbe = await Amnezia.ProbeConnection("1", offlineProfile);
    Require(!offlineProbe.HttpsVerified && offlineProbe.Message == "Ни одно TCP-соединение не установлено. Handshake отдельно не измерен" +
        "\n\nCloudflare\nTCP × · TLS — · HTTPS —" +
        "\n\nGoogle\nTCP × · TLS — · HTTPS —" +
        "\n\nQuad9\nTCP × · TLS — · HTTPS —", "Embedded engine reports each destination through the offline peer: " + offlineProbe);
    using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(4));
    try {
        Panel.Check(d.Origin, env.Key, timeout.Token).GetAwaiter().GetResult();
        throw new Exception("Test panel must be offline");
    } catch (System.Net.Http.HttpRequestException) { } catch (OperationCanceledException) { }
    Require(Amnezia.Status()==null,"Disposable CI needs an unused tunnel name.");
    Amnezia.InstallBundledEngine();
    Amnezia.InstallBundledEngine();
    Require(Amnezia.EngineInstalled, "Private engine installed");
    var original = Vault.Read();
    try {
        Vault.Save(original with { Device = d with { Envelope = env } });
        Amnezia.Apply(Amnezia.ForEntry(conf, null));
        Require(Amnezia.Status()==ServiceControllerStatus.Running,"Official Windows tunnel service");
        PairingUiTest.CheckRunningService();
        StandardUser.Run(() => {
            Amnezia.Request("--disconnect");
            Require(Amnezia.Status() == ServiceControllerStatus.Stopped, "Standard user stopped prepared tunnel");
            MainWindow.ApplyConfirmedRoute(p, false);
            Require(Amnezia.Status() == ServiceControllerStatus.Stopped, "Route undo leaves idle VPN stopped");
            MainWindow.ApplyConfirmedRoute(p, true);
            Require(Amnezia.Status() == ServiceControllerStatus.Running, "Confirmed route starts the signed profile as standard user");
        });
    } finally { Vault.Save(original); Amnezia.Disconnect(); }
    Require(Amnezia.Status()==null,"Service stopped");
}
Console.WriteLine("Passed: pairing, profile, DPAPI, adapter, signed updates and selected driver checks.");
