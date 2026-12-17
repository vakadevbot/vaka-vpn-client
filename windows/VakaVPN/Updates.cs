using System.Security.Principal;
using System.Security.Cryptography.X509Certificates;
using System.Text.RegularExpressions;

namespace VakaVPN;

internal sealed record WindowsAsset(string Product, string Version, string Name, long Size, string Sha256);
internal sealed record UpdateProof(string Payload, string Signature);
internal sealed record Release(WindowsAsset Asset, UpdateProof Proof, Uri Download);

internal static class Updates
{
    internal const string AssetName = "VakaVPN-Windows-x64.exe";
    private const long Limit = 192L * 1024 * 1024;
    private static readonly HttpClient Http = new(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false })
        { Timeout = TimeSpan.FromMinutes(4) };
    private static string Cache => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "VakaVPN", "updates");
    private static Version Installed => typeof(Updates).Assembly.GetName().Version!;

    internal static Version? ParseTag(string? tag)
    {
        if (tag == null || !Regex.IsMatch(tag, @"^v[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}\z") ||
            !Version.TryParse(tag[1..], out var version)) return null;
        return new Version(version.Major, version.Minor, version.Build, 0);
    }

    internal static bool IsNewer(string? tag, Version installed) => ParseTag(tag) > installed;

    private static RSA PublicKey()
    {
        using var stream = typeof(Updates).Assembly.GetManifestResourceStream("VakaVPN.release.cer")!;
        using var data = new MemoryStream(); stream.CopyTo(data);
        using var cert = new X509Certificate2(data.ToArray());
        return cert.GetRSAPublicKey()!;
    }

    internal static WindowsAsset Authenticate(UpdateProof proof, RSA key)
    {
        var bytes = Convert.FromBase64String(proof.Payload);
        if (!key.VerifyData(bytes, Convert.FromBase64String(proof.Signature), HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1))
            throw new CryptographicException("Подпись обновления не совпала.");
        var file = JsonSerializer.Deserialize<WindowsAsset>(bytes, Vault.Json) ?? throw new InvalidDataException();
        if (file.Product != "VakaVPN-Windows-x64" || file.Name != AssetName || file.Size <= 0 || file.Size > Limit ||
            !Regex.IsMatch(file.Sha256, "^[0-9a-f]{64}$") || !Regex.IsMatch(file.Version, @"^\d{1,6}\.\d{1,6}\.\d{1,6}$"))
            throw new InvalidDataException("Некорректное описание обновления.");
        return file;
    }

    internal static async Task<(Version Version, Release? Update)> Latest()
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, Panel.Repository + "/releases/latest");
        req.Headers.UserAgent.ParseAdd("VakaVPN-Windows/1");
        req.Headers.CacheControl = new() { NoCache = true };
        using var r = await Http.SendAsync(req);
        r.EnsureSuccessStatusCode();
        using var doc = JsonDocument.Parse(await r.Content.ReadAsByteArrayAsync());
        var root = doc.RootElement;
        string? tag = root.GetProperty("tag_name").GetString();
        var version = ParseTag(tag) ?? throw new InvalidDataException("Некорректная версия релиза.");
        if (version <= Installed) return (version, null);
        var match = Regex.Match(root.GetProperty("body").GetString() ?? "", @"<!-- vakavpn-windows-v1:([a-zA-Z0-9+/=]+)\.([a-zA-Z0-9+/=]+) -->");
        if (!match.Success) throw new InvalidDataException("У релиза отсутствует подпись для Windows.");
        var proof = new UpdateProof(match.Groups[1].Value, match.Groups[2].Value);
        using var key = PublicKey();
        var asset = Authenticate(proof,key);
        var item = root.GetProperty("assets").EnumerateArray().Single(e => e.GetProperty("name").GetString() == AssetName);
        var url = new Uri(item.GetProperty("browser_download_url").GetString()!);
        if (tag != "v" + asset.Version || asset.Size != item.GetProperty("size").GetInt64() ||
            url.Scheme != "https" || url.Host != "github.com" || url.UserInfo.Length != 0)
            throw new InvalidDataException("Обновление относится к другому релизу.");
        return (version, new Release(asset,proof,url));
    }

    internal static void VerifyFile(string path, WindowsAsset expected)
    {
        using var f = File.OpenRead(path);
        if (f.Length != expected.Size || !Convert.ToHexString(SHA256.HashData(f)).Equals(expected.Sha256,StringComparison.OrdinalIgnoreCase))
            throw new CryptographicException("Контрольная сумма обновления не совпала.");
    }

    private static async Task Download(Uri url, string path, long expected,IProgress<int>? progress)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromMinutes(4));
        for (int hop = 0; hop < 4; hop++) {
            if (url.Scheme != "https" || url.UserInfo.Length != 0 || url.Host is not ("github.com" or "release-assets.githubusercontent.com"))
                throw new InvalidDataException("Недопустимый адрес обновления.");
            using var r = await Http.GetAsync(url,HttpCompletionOption.ResponseHeadersRead,deadline.Token);
            if ((int)r.StatusCode is >= 300 and < 400 && r.Headers.Location is {} next) { url = new Uri(url,next); continue; }
            r.EnsureSuccessStatusCode();
            if (r.Content.Headers.ContentLength is long length && length != expected) throw new InvalidDataException("Неверный размер обновления.");
            using var input = await r.Content.ReadAsStreamAsync(deadline.Token);
            using var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None);
            byte[] buf = new byte[65536]; long total = 0; int n, last=-1;
            while ((n = await input.ReadAsync(buf,deadline.Token)) > 0) {
                if ((total += n) > expected) throw new InvalidDataException("Файл обновления слишком большой.");
                await output.WriteAsync(buf.AsMemory(0,n),deadline.Token);
                int percent=(int)(total*100/expected);
                while (progress != null && last < percent) {
                    progress.Report(++last);
                    await Task.Delay(17,deadline.Token);
                }
            }
            return;
        }
        throw new IOException("Не удалось скачать обновление.");
    }

    internal static async Task Begin(Release release,IProgress<int>? progress=null,Func<bool>? inBackground=null)
    {
        RequireStandardUser();
        string target = Environment.ProcessPath!;
        string parent = Path.GetDirectoryName(target)!;
        // A portable installation updates with the current user's privileges.
        string probe = Path.Combine(parent,Path.GetRandomFileName());
        using (new FileStream(probe,FileMode.CreateNew,FileAccess.Write,FileShare.None,1,FileOptions.DeleteOnClose)) {}
        Directory.CreateDirectory(Cache);
        string dir = Path.Combine(Cache, release.Asset.Sha256[..32]);
        Directory.CreateDirectory(dir);
        string exe = Path.Combine(dir,AssetName);
        bool cached=false;
        if(File.Exists(exe)){
            try{VerifyFile(exe,release.Asset);cached=true;}catch(CryptographicException){File.Delete(exe);}
        }
        if(!cached){
            string part=Path.Combine(dir,Path.GetRandomFileName());
            try {await Download(release.Download,part,release.Asset.Size,progress);VerifyFile(part,release.Asset);File.Move(part,exe,true);}
            finally{File.Delete(part);}
        } else {progress?.Report(100);ClientJournal.Record("Обновление · используем проверенный файл "+release.Asset.Version);}
        VerifyFile(exe,release.Asset);
        await File.WriteAllBytesAsync(Path.Combine(dir,"proof.json"),JsonSerializer.SerializeToUtf8Bytes(release.Proof,Vault.Json));
        var context = new InstallContext(Installed.ToString(3),Vault.Read().Device?.Challenge);
        await File.WriteAllBytesAsync(Path.Combine(dir,"install.json"),JsonSerializer.SerializeToUtf8Bytes(context,Vault.Json));
        var psi = new ProcessStartInfo(exe) { UseShellExecute=false };
        psi.ArgumentList.Add("--apply-update"); psi.ArgumentList.Add(target); psi.ArgumentList.Add(Environment.ProcessId.ToString());
        if (inBackground?.Invoke()==true) psi.ArgumentList.Add("--background");
        using var locked = File.Open(exe,FileMode.Open,FileAccess.Read,FileShare.Read);
        VerifyFile(exe,release.Asset);
        Process.Start(psi)?.Dispose();
    }

    private sealed record InstallContext(string Version,string? Binding);
    internal static string RecordReplacementFailure(Exception failure)
    {
        string dir=Path.GetDirectoryName(Environment.ProcessPath!)!;
        if(!string.Equals(Path.GetDirectoryName(dir),Cache,StringComparison.OrdinalIgnoreCase) || !Guid.TryParseExact(Path.GetFileName(dir),"N",out _))
            return failure.GetType().Name;
        var state=Vault.Read();
        var context=JsonSerializer.Deserialize<InstallContext>(File.ReadAllBytes(Path.Combine(dir,"install.json")),Vault.Json);
        if(context?.Binding!=state.Device?.Challenge)state=state with{Device=null};
        return RecordFailure(failure,"Замена приложения",Installed.ToString(3),context?.Version??"?",state);
    }

    internal static string RecordFailure(Exception error, string stage, string target, string version, Saved state)
    {
        string reason=Regex.Replace(error.GetType().Name+" · "+error.Message,@"https?://\S+","[URL]").Replace("\r"," ").Replace("\n"," ");
        if(reason.Length>450)reason=reason[..450];
        bool vpn=Amnezia.IsActive(Amnezia.Status());
        ClientJournal.Record($"{stage} · {version} → {target} · {reason} · VPN "+(vpn?"включён":"выключен"));
        if(state.Device is {} identity)
            ClientFeedback.Enqueue(identity,"update-errors",new { @event=Guid.NewGuid(),platform="windows",version,target,stage,reason,vpn,occurred=DateTimeOffset.UtcNow.ToUnixTimeSeconds() });
        return reason;
    }

    internal static void Finish(string[] args)
    {
        RequireStandardUser();
        bool background=args.Length==4 && args[3]=="--background";
        if ((!background && args.Length!=3) || !int.TryParse(args[2],out int pid)) throw new InvalidDataException();
        string source = Environment.ProcessPath!, dir = Path.GetDirectoryName(source)!, target = Path.GetFullPath(args[1]);
        if (!string.Equals(Path.GetDirectoryName(dir),Cache,StringComparison.OrdinalIgnoreCase) ||
            !Guid.TryParseExact(Path.GetFileName(dir),"N",out _) || !target.EndsWith(".exe",StringComparison.OrdinalIgnoreCase) ||
            FileVersionInfo.GetVersionInfo(target).ProductName != "VakaVPN") throw new InvalidDataException();
        var proof = JsonSerializer.Deserialize<UpdateProof>(File.ReadAllBytes(Path.Combine(dir,"proof.json")),Vault.Json)!;
        using var key = PublicKey();
        var expected = Authenticate(proof,key);
        if (Installed.ToString(3) != expected.Version) throw new InvalidDataException("Неверная версия приложения.");
        var old = FileVersionInfo.GetVersionInfo(target);
        if (new Version(old.FileMajorPart,old.FileMinorPart,old.FileBuildPart) >= Version.Parse(expected.Version))
            throw new InvalidDataException("Эта версия уже установлена.");
        VerifyFile(source,expected);
        try {
            using var previous = Process.GetProcessById(pid);
            if (!previous.HasExited && (!string.Equals(previous.MainModule?.FileName,target,StringComparison.OrdinalIgnoreCase) || !previous.WaitForExit(30000)))
                throw new IOException("Закройте предыдущую версию VakaVPN.");
        } catch (ArgumentException) { /* Already closed. */ }
        catch (InvalidOperationException) { /* Exited between lookup and inspection. */ }
        string draft = Path.Combine(Path.GetDirectoryName(target)!,Path.GetRandomFileName()), backup = draft + ".bak";
        try {
            File.Copy(source,draft); VerifyFile(draft,expected);
            File.Replace(draft,target,backup);
            WindowFrame.RefreshIcon(target);
            try {
                var restart=new ProcessStartInfo(target) { UseShellExecute=false };
                restart.ArgumentList.Add("--after-update");
                if (background) restart.ArgumentList.Add("--background");
                Process.Start(restart)?.Dispose();
            }
            catch { File.Replace(backup,target,null); throw; }
            File.Delete(backup);
        } finally { File.Delete(draft); }
    }

    private static void RequireStandardUser()
    {
        if (new WindowsPrincipal(WindowsIdentity.GetCurrent()).IsInRole(WindowsBuiltInRole.Administrator))
            throw new UnauthorizedAccessException("Запустите клиент без повышения прав.");
    }

    internal static void Cleanup()
    {
        if (!Directory.Exists(Cache)) return;
        foreach (var dir in new DirectoryInfo(Cache).EnumerateDirectories()) {
            if (!Guid.TryParseExact(dir.Name,"N",out _) || (dir.Attributes & FileAttributes.ReparsePoint) != 0 ||
                dir.LastWriteTimeUtc >= DateTime.UtcNow.AddHours(-2)) continue;
            try {
                string staged=Path.Combine(dir.FullName,AssetName);
                if(File.Exists(staged) && Version.TryParse(FileVersionInfo.GetVersionInfo(staged).FileVersion,out var version) && version>Installed)continue;
                dir.Delete(true);
            } catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
    }
}
