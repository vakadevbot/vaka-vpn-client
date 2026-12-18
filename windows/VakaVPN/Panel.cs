using System.Text.Json.Serialization;

namespace VakaVPN;

internal sealed record ParameterValue(string Id, string Name, string? Provider=null, string? Country=null, bool Warning=false);
internal sealed record RouteParameter(string Id, string Name, ParameterValue[] Values);
internal sealed record Preset(string? Id, string Name, string[] Route, string Protocol, bool Active, RouteParameter[]? Parameters=null);

internal sealed record TrafficPolicy(
    string Name = "Свои правила", string? Id = null, bool Split = false,
    [property:JsonPropertyName("kill_switch")] bool KillSwitch = false,
    [property:JsonPropertyName("site_action")] string SiteAction = "direct",
    [property:JsonPropertyName("app_action")] string AppAction = "direct",
    string[]? Sites = null,
    [property:JsonPropertyName("windows_apps")] string[]? WindowsApps = null,
    [property:JsonPropertyName("android_apps")] string[]? AndroidApps = null,
    [property:JsonPropertyName("vpn_sites")] string[]? VpnSites=null,
    [property:JsonPropertyName("vpn_windows_apps")] string[]? VpnWindowsApps=null,
    [property:JsonPropertyName("vpn_android_apps")] string[]? VpnAndroidApps=null)
{
        internal bool Matches(TrafficPolicy candidate) {
            if (candidate.Id != Id) return false;
            var a = Separate();
            var b = candidate.Separate();
            static bool Same(string[]? x, string[]? y) => new HashSet<string>(x ?? []).SetEquals(y ?? []);
            return Same(a.Sites,b.Sites) && Same(a.VpnSites,b.VpnSites)
                && Same(a.WindowsApps,b.WindowsApps) && Same(a.VpnWindowsApps,b.VpnWindowsApps)
                && Same(a.AndroidApps,b.AndroidApps) && Same(a.VpnAndroidApps,b.VpnAndroidApps);
        }
    internal TrafficPolicy Separate() => this with {
        Sites=SiteAction=="vpn"?[]:Sites, WindowsApps=AppAction=="vpn"?[]:WindowsApps, AndroidApps=AppAction=="vpn"?[]:AndroidApps,
        VpnSites=SiteAction=="vpn"?(Sites??[]).Concat(VpnSites??[]).Distinct().ToArray():VpnSites,
        VpnWindowsApps=AppAction=="vpn"?(WindowsApps??[]).Concat(VpnWindowsApps??[]).Distinct().ToArray():VpnWindowsApps,
        VpnAndroidApps=AppAction=="vpn"?(AndroidApps??[]).Concat(VpnAndroidApps??[]).Distinct().ToArray():VpnAndroidApps,
        SiteAction="direct",AppAction="direct"
    };
    [JsonIgnore] public bool Enabled => Split || KillSwitch;
}
internal sealed record Profile(int Version, string Format, string Protocol, string Challenge, long Issued,
    string Account, string Device, string Config, string[] Relays, string[]? Route = null, string? EntryRevision = null, string? EntryMessage = null, long Connection = 0,
    [property: JsonPropertyName("can_switch")] bool CanSwitch = false, Preset[]? Presets = null, string? DiagnosticContext = null, bool RouteUndo = false, [property:JsonPropertyName("traffic_presets")] TrafficPolicy[]? TrafficPresets = null, [property:JsonPropertyName("personal_templates")] TrafficPolicy[]? PersonalTemplates=null, [property:JsonPropertyName("client_release")] string? ClientRelease=null,string? ConnectionName=null,string? ExitAddress=null, [property:JsonPropertyName("default_traffic_preset")] string? DefaultTrafficPreset=null, [property:JsonPropertyName("traffic_access")] string TrafficAccess="edit");
internal sealed record Catalog(string Kind, string Challenge, string Nonce, long Connection,
    [property: JsonPropertyName("can_switch")] bool CanSwitch, Preset[] Presets, [property:JsonPropertyName("traffic_presets")] TrafficPolicy[]? TrafficPresets = null, [property:JsonPropertyName("personal_templates")] TrafficPolicy[]? PersonalTemplates=null, [property:JsonPropertyName("client_release")] string? ClientRelease=null, [property:JsonPropertyName("default_traffic_preset")] string? DefaultTrafficPreset=null, [property:JsonPropertyName("traffic_access")] string TrafficAccess="edit");
internal sealed class CatalogOnly(Catalog catalog) : Exception
{
    internal Catalog Value { get; } = catalog;
}
internal sealed record Envelope(string Key, string Payload, string Signature);
internal sealed record Channel(long Revision, string Origin);
internal sealed record Identity(string Name, long Created, string Secret, string Origin, Envelope? Envelope, string? TrustedKey = null, Dictionary<long,string>? ProfileCache = null,
    Dictionary<long,string>? ProfileSignatures = null, long PendingSelection = 0)
{
    internal string? SigningKey => Envelope?.Key ?? TrustedKey;
    internal string Challenge => Convert.ToHexString(SHA256.HashData(Encoding.ASCII.GetBytes(Secret))).ToLowerInvariant();
}
internal sealed record TunnelSession(string Binding, long Connection, DateTimeOffset Since);
internal sealed record CachedCheck(string Text, string Path);
internal sealed record CheckPath(long Selected, long Active)
{
    internal static CheckPath From(Profile? profile, TunnelSession? session) =>
        new(profile?.Connection ?? 0, session?.Connection ?? 0);
}
internal sealed record ScreenCache(string Binding, string Origin, Panel.Workspace View,
    DateTimeOffset Updated, Dictionary<string,CachedCheck>? Results=null, DateTimeOffset? Checked=null, CheckPath? Path=null);
internal sealed record Saved(Channel Channel, string? Override = null, Identity? Device = null, string? EntryNotice = null, bool ApplyEntry = false, TrafficPolicy? Traffic = null, Dictionary<string,TrafficPolicy[]>? LocalTemplates=null, string? ResumeAfterUpdate=null, bool AutoConnect=false, TunnelSession? Session=null, bool StartMinimized=false, int GuideStep=0, bool? CustomTraffic=null, ScreenCache? Screens=null, string? TrafficSource=null, string? SeenRelease=null, bool DisableImpulse=false)
{
    internal string Address => Override ?? Channel.Origin;
    internal bool OwnsTraffic => CustomTraffic ?? (Traffic is { } p &&
        (p.Split || p.Id != null || p.Name != "Свои правила" || !p.KillSwitch ||
         new[] {p.Sites, p.VpnSites, p.WindowsApps, p.VpnWindowsApps, p.AndroidApps, p.VpnAndroidApps}
             .Any(rules => rules is { Length: > 0 })));

    internal static string Source(TrafficPolicy policy, Profile? profile)
    {
        if (!policy.Split || policy.Id == null) return "local";
        if (profile?.TrafficPresets?.Any(policy.Matches) == true) return "panel";
        return profile?.PersonalTemplates?.Any(policy.Matches) == true ? "personal" : "local";
    }

    internal Saved WithTrafficDefault(Profile? profile)
    {
        TrafficPolicy? preset;
        bool restricted = profile?.TrafficAccess is "read" or "hidden";
        if (OwnsTraffic && !restricted) {
            if (TrafficSource is not ("panel" or "personal")) return this;
            var templates = TrafficSource == "panel" ? profile?.TrafficPresets : profile?.PersonalTemplates;
            preset = templates?.FirstOrDefault(item => item.Id == Traffic?.Id);
            if (profile != null && preset == null) return this;
        } else {
            preset = profile?.DefaultTrafficPreset is string id
                ? profile.TrafficPresets?.FirstOrDefault(item => item.Id == id) : null;
        }
        bool kill = Traffic?.KillSwitch == true;
        var effective = preset != null ? preset with { Split = true, KillSwitch = kill } :
            kill ? new TrafficPolicy(KillSwitch: true) : null;
        if (!(restricted && OwnsTraffic) && JsonSerializer.Serialize(effective, Vault.Json) == JsonSerializer.Serialize(Traffic, Vault.Json))
            return this;
        return this with { Traffic = effective, CustomTraffic = !restricted && OwnsTraffic && profile != null, TrafficSource = restricted || profile == null ? null : TrafficSource };
    }
}

internal static class Vault
{
    internal static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private static readonly string Folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "VakaVPN");
    private static readonly string FileName = Path.Combine(Folder, "device.bin");

    internal static Saved Read()
    {
        if (File.Exists(FileName))
            return JsonSerializer.Deserialize<Saved>(ProtectedData.Unprotect(File.ReadAllBytes(FileName), null,
                DataProtectionScope.CurrentUser), Json) ?? throw new InvalidDataException();
        using var embedded = typeof(Vault).Assembly.GetManifestResourceStream("VakaVPN.channel.json")!;
        return new Saved(JsonSerializer.Deserialize<Channel>(embedded, Json)!);
    }

    internal static void Save(Saved state)
    {
        var encrypted = ProtectedData.Protect(JsonSerializer.SerializeToUtf8Bytes(state, Json), null, DataProtectionScope.CurrentUser);
        Directory.CreateDirectory(Folder);
        var temp = Path.Combine(Folder, Path.GetRandomFileName());
        try { File.WriteAllBytes(temp, encrypted); File.Move(temp, FileName, true); }
        finally { File.Delete(temp); }
    }
}

internal sealed record Health(string Service, int Version, string Origin, string Nonce, string Signature);

internal static class Panel
{
    private static readonly HttpClient Http = new(new JournalHandler())
        { Timeout = TimeSpan.FromSeconds(8), MaxResponseContentBufferSize = 262144 };
    private static readonly HttpClient Commands = new(new JournalHandler())
        { Timeout = TimeSpan.FromSeconds(90), MaxResponseContentBufferSize = 262144 };
    internal const string Repository = "https://api.github.com/repositories/1488748906";

    internal static string Origin(string text)
    {
        if (!Uri.TryCreate(text.Trim(), UriKind.Absolute, out var u) || u.Scheme != "https" ||
            u.UserInfo.Length != 0 || u.AbsolutePath != "/" || u.Query.Length != 0 || u.Fragment.Length != 0)
            throw new InvalidDataException("Укажите HTTPS-адрес кабинета без пути.");
        return u.GetLeftPart(UriPartial.Authority);
    }

    private static string Nonce(int bytes) => Convert.ToHexString(RandomNumberGenerator.GetBytes(bytes)).ToLowerInvariant();
    internal static Identity NewDevice(string name, string address)
    {
        name = name.Trim();
        if (name.Length is 0 or > 100 || name.Any(char.IsControl))
            throw new InvalidDataException("Введите название устройства (до 100 символов).");
        return new(name, DateTimeOffset.UtcNow.ToUnixTimeSeconds(), Nonce(32), Origin(address), null);
    }

    internal static Uri Pairing(Identity d) => new($"{d.Origin}/#pair={d.Challenge}&time={d.Created}&platform=windows&versions={string.Join(",", Amnezia.Versions)}&flow=devices");

    internal sealed record DeviceItem(long Id, string Name);
    internal sealed record ConnectionItem(long Id, string Name, string Status, string Protocol,string[]? Route=null, bool? Available=null, [property:JsonPropertyName("probe_available")] bool ProbeAvailable=false,
        [property:JsonPropertyName("probe_confirmable")] bool ProbeConfirmable=false,
        [property:JsonPropertyName("probe_expires_at")] long? ProbeExpiresAt=null,
        [property:JsonPropertyName("can_attempt")] bool? CanAttempt=null)
    {
        internal bool Selectable => (CanAttempt ?? (Available != false || ProbeAvailable)) && Status == "Active" && Amnezia.Versions.Contains(Protocol);
    }
    internal sealed record ReviewItem(int Id,string Name,string Route,string Status,long Submitted,long? Decided,string? Comment,long? Connection,bool Seen=false,bool Notified=false) {
        internal bool Approved=>Status=="approved";
        internal bool Visible=>Status!="rejected" || Decided+72*3600>DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        internal string Title=>Approved?"Подключение одобрено":"Заявка отклонена";
        internal string Details=>Name+" · "+Route+"\nПодана "+Local(Submitted)+(Decided is long d?(Approved?"\nОдобрена ":"\nОтклонена ")+Local(d):"")+(string.IsNullOrEmpty(Comment)?"":"\n\n"+Comment);
        private static string Local(long value)=>DateTimeOffset.FromUnixTimeSeconds(value).LocalDateTime.ToString("g");
    }
    internal sealed record RouteItem(string? Id, string Name, RouteParameter[]? Parameters=null,string Validation="auto");
    internal sealed record CheckService(string Name, string Url);
    internal sealed record Workspace(long? Device, string? Name, long? Selected, DeviceItem[]? Devices,
        ConnectionItem[]? Connections, RouteItem[]? Routes,
        [property: JsonPropertyName("can_create_device")] bool CanCreateDevice,
        [property: JsonPropertyName("can_create_connection")] bool CanCreateConnection, [property:JsonPropertyName("client_release")] string? ClientRelease=null,
        [property:JsonPropertyName("can_delete_connection")] bool CanDeleteConnection=false, CheckService[]? Services=null, ReviewItem[]? Reviews=null, ReviewItem[]? Decisions=null);

    internal static Workspace WithoutConnection(Workspace view, long id) => view with {
        Connections = view.Connections?.Where(c => c.Id != id).ToArray(),
        Selected = view.Selected == id ? null : view.Selected
    };

    internal static async Task<Workspace?> GetWorkspace(Identity device, CancellationToken token)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, device.Origin + "/api/portal/mobile/workspace?orbita=true&versions=" + string.Join(",", Amnezia.Versions));
        request.Headers.Authorization = new("Bearer", device.Secret);
        using var response = await Http.SendAsync(request, token);
        if (response.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.NotFound) return null;
        response.EnsureSuccessStatusCode();
        return JsonSerializer.Deserialize<Workspace>(await response.Content.ReadAsByteArrayAsync(token), Vault.Json);
    }

    internal static async Task<(string Protocol, string Config, string? Receipt)> ProbeProfile(Identity device, long id, CancellationToken token)
    {
        string nonce = Nonce(16);
        using var request = new HttpRequestMessage(HttpMethod.Post, device.Origin + $"/api/portal/mobile/connections/{id}/probe");
        request.Headers.Authorization = new("Bearer", device.Secret);
        request.Headers.Add("Origin", device.Origin);
        request.Content = new StringContent(JsonSerializer.Serialize(new { nonce }), Encoding.UTF8, "application/json");
        using var response = await Commands.SendAsync(request, token);
        response.EnsureSuccessStatusCode();
        var envelope = JsonSerializer.Deserialize<Envelope>(await response.Content.ReadAsByteArrayAsync(), Vault.Json)
            ?? throw new InvalidDataException("Пустой ответ панели");
        byte[] bytes = Convert.FromBase64String(envelope.Payload);
        if (device.SigningKey != null && device.SigningKey != envelope.Key || !Signed(envelope.Key, bytes, envelope.Signature))
            throw new InvalidDataException("Не удалось подтвердить подпись панели");
        using var doc = JsonDocument.Parse(bytes);
        var data = doc.RootElement;
        if (data.GetProperty("kind").GetString() != "device-path-probe" || data.GetProperty("nonce").GetString() != nonce
            || data.GetProperty("challenge").GetString() != device.Challenge || data.GetProperty("connection").GetInt64() != id)
            throw new InvalidDataException("Ответ панели устарел");
        return (data.GetProperty("protocol").GetString()!, data.GetProperty("config").GetString()!,
            data.TryGetProperty("receipt", out var receipt) && receipt.ValueKind == JsonValueKind.String ? receipt.GetString() : null);
    }

    internal static async Task<long> ConfirmProbe(Identity device, long id, string receipt, CancellationToken token)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, device.Origin + $"/api/portal/mobile/connections/{id}/probe/confirm");
        request.Headers.Authorization = new("Bearer", device.Secret);
        request.Headers.Add("Origin", device.Origin);
        request.Content = new StringContent(JsonSerializer.Serialize(new { receipt }), Encoding.UTF8, "application/json");
        using var response = await Commands.SendAsync(request, token);
        response.EnsureSuccessStatusCode();
        using var doc = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync(token));
        var data = doc.RootElement;
        if (!data.GetProperty("available").GetBoolean() || !data.GetProperty("expires_at").TryGetInt64(out long end))
            throw new InvalidDataException("Панель не подтвердила доступность подключения");
        return end;
    }

    private static readonly System.Text.RegularExpressions.Regex IssuedField = new(@"""issued"":[0-9]+");
    internal static string ProfileHash(string raw) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(IssuedField.Replace(raw, "\"issued\":0", 1)))).ToLowerInvariant();

    internal static string RestorePayload(string raw, long issued) =>
        Convert.ToBase64String(Encoding.UTF8.GetBytes(IssuedField.Replace(raw, "\"issued\":" + issued, 1)));

    internal sealed class ProfileFailure(string reason) : IOException(reason) { }

    private static async Task<ProfileFailure> Failure(HttpResponseMessage response)
    {
        string reason = $"Панель не смогла собрать профиль VPN (HTTP {(int)response.StatusCode})";
        try {
            using var error = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync());
            if (error.RootElement.TryGetProperty("detail", out var item) && item.ValueKind == JsonValueKind.String &&
                item.GetString() is { Length: <= 220 } detail) {
                if (detail.StartsWith("Не удалось выдать профиль.")) return new(detail);
                if (detail is "Нода подтверждает новый профиль" or "Ноды подтверждают изменение маршрута"
                    or "Подключение недоступно для этого клиента" or "Конфигурация временно недоступна") reason = detail;
            }
        } catch (JsonException) {}
        if (response.Headers.TryGetValues("X-Request-ID", out var ids) &&
            ids.FirstOrDefault() is {Length: 32} id && id.All(Uri.IsHexDigit)) reason += " · ID " + id;
        return new(reason);
    }

    internal sealed class SelectionDenied() : IOException("Панель отклонила выбор подключения.") { }

    internal static Identity? CachedSelection(Identity device, long id, long now)
    {
        if (device.Envelope is not {} current || id <= 0 ||
            device.ProfileCache?.GetValueOrDefault(id) is not {} raw ||
            device.ProfileSignatures?.GetValueOrDefault(id) is not {} signature) return null;
        var envelope = new Envelope(current.Key, Convert.ToBase64String(Encoding.UTF8.GetBytes(raw)), signature);
        try {
            var profile = Verify(device, envelope);
            if (profile.Connection != id || profile.Issued < now - 86400 || profile.Issued > now + 60 ||
                profile.TrafficAccess != Verify(device, current).TrafficAccess) return null;
            return device with { Envelope = envelope, PendingSelection = id };
        } catch (Exception e) when (e is CryptographicException or JsonException or InvalidDataException or FormatException) {
            return null;
        }
    }

    internal static async Task<Envelope?> SelectProfile(Identity device, long connection)
    {
        string? raw = device.ProfileCache?.GetValueOrDefault(connection);
        using var request = new HttpRequestMessage(HttpMethod.Post, device.Origin + "/api/portal/mobile/connection");
        request.Headers.Authorization = new("Bearer", device.Secret);
        request.Headers.Add("Origin", device.Origin);
        request.Content = new StringContent(JsonSerializer.Serialize(new {
            connection, include_profile = true, cached_hash = raw == null ? null : ProfileHash(raw)
        }), Encoding.UTF8, "application/json");
        using var response = await Http.SendAsync(request);
        if (device.PendingSelection == connection && (int)response.StatusCode is 401 or 403 or 404 or 409 or 410)
            throw new SelectionDenied();
        if ((int)response.StatusCode >= 500) throw await Failure(response);
        using var body = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync());
        var root = body.RootElement;
        if (!response.IsSuccessStatusCode)
            throw new InvalidDataException(root.TryGetProperty("detail", out var detail) && detail.ValueKind == JsonValueKind.String
                ? detail.GetString() : "Панель не подтвердила выбор подключения");
        if (!root.TryGetProperty("profile", out var envelope)) return null;
        string payload = envelope.TryGetProperty("payload", out var full) ? full.GetString()!
            : RestorePayload(raw ?? throw new InvalidDataException(), envelope.GetProperty("issued").GetInt64());
        return new(envelope.GetProperty("key").GetString()!, payload, envelope.GetProperty("signature").GetString()!);
    }

    internal static async Task WorkspaceAction(Identity device, string path, object values)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, device.Origin + "/api/portal/mobile/" + path);
        request.Headers.Authorization = new("Bearer", device.Secret);
        request.Headers.Add("Origin", device.Origin);
        request.Content = new StringContent(JsonSerializer.Serialize(values), Encoding.UTF8, "application/json");
        using var response = await Commands.SendAsync(request);
        if (response.IsSuccessStatusCode) return;
        string reason = $"Действие не выполнено (HTTP {(int)response.StatusCode})";
        using var error = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync());
        if (error.RootElement.TryGetProperty("detail", out var detail) && detail.ValueKind == JsonValueKind.String)
            reason = detail.GetString() ?? reason;
        throw new InvalidDataException(reason);
    }

    internal static async Task<Channel?> ChannelUpdate(long revision, CancellationToken token = default)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, Repository + "/contents/channel.json?ref=main");
        request.Headers.UserAgent.ParseAdd("VakaVPN-Windows/1");
        request.Headers.Accept.ParseAdd("application/vnd.github.raw+json");
        using var r = await Http.SendAsync(request, token);
        r.EnsureSuccessStatusCode();
        var c = JsonSerializer.Deserialize<Channel>(await r.Content.ReadAsByteArrayAsync(), Vault.Json);
        return c != null && c.Revision > revision ? c with { Origin = Origin(c.Origin) } : null;
    }

    internal static bool Signed(string key, byte[] payload, string signature)
    {
        using var e = ECDsa.Create();
        e.ImportSubjectPublicKeyInfo(Convert.FromBase64String(key), out _);
        return e.KeySize == 256 && e.VerifyData(payload, Convert.FromBase64String(signature), HashAlgorithmName.SHA256,
            DSASignatureFormat.Rfc3279DerSequence);
    }

    internal static async Task Check(string address, string? key, CancellationToken token = default)
    {
        string nonce = Nonce(16);
        using var r = await Http.GetAsync(Origin(address) + "/api/portal/mobile/health?nonce=" + nonce, token);
        r.EnsureSuccessStatusCode();
        var h = JsonSerializer.Deserialize<Health>(await r.Content.ReadAsByteArrayAsync(), Vault.Json);
        if (h == null || h.Service != "vpn-panel" || h.Version != 1 || h.Nonce != nonce || h.Origin != address)
            throw new InvalidDataException("Ответ кабинета не распознан.");
        if (key != null && !Signed(key, Encoding.UTF8.GetBytes($"vpn-panel-health/v1\n{address}\n{nonce}"), h.Signature))
            throw new CryptographicException("Ключ кабинета изменился. Проверьте адрес у администратора.");
    }

    internal static Profile Verify(Identity d, Envelope e)
    {
        var bytes = Convert.FromBase64String(e.Payload);
        if ((d.SigningKey != null && e.Key != d.SigningKey) || !Signed(e.Key, bytes, e.Signature))
            throw new CryptographicException("Не удалось подтвердить подпись профиля.");
        var p = JsonSerializer.Deserialize<Profile>(bytes, Vault.Json) ?? throw new InvalidDataException();
        if (p.Version != 1 || p.Challenge != d.Challenge || p.Format != (Amnezia.Proxy(p.Protocol) ? "vaka-proxy-v1" : "amneziawg-conf") ||
            !Amnezia.Versions.Contains(p.Protocol) || p.Relays == null)
            throw new InvalidDataException("Профиль несовместим с этим клиентом.");
        if (Amnezia.Proxy(p.Protocol)) {
            if (p.Relays.Length != 0 || Amnezia.ProxyEndpoint(p.Config).Version != p.Protocol)
                throw new InvalidDataException("Профиль VPN повреждён");
        } else {
            if (p.Config.StartsWith('{')) throw new InvalidDataException("Неверный формат профиля");
            Amnezia.Validate(p.Config);
        }
        return p;
    }

    internal static async Task<(long Id, Envelope? Profile)> SwitchPreset(Identity device, Profile current, Preset? selected, Guid operation, CancellationToken token, Dictionary<string,string>? answers=null)
    {
        if (selected == null && !current.RouteUndo) throw new InvalidDataException("Для отмены переключения обновите панель управления.");
        if (current.Challenge != device.Challenge || current.Connection <= 0 || !current.CanSwitch ||
            (selected != null && current.Presets?.Any(p => p.Id == selected.Id) != true))
            throw new InvalidDataException("Выбор маршрута изменился. Обновите список.");
        using var request = new HttpRequestMessage(HttpMethod.Post, device.Origin + "/api/portal/mobile/preset?include_profile=true");
        request.Headers.Authorization = new("Bearer", device.Secret);
        request.Headers.Add("Origin", device.Origin);
        request.Content = new StringContent(JsonSerializer.Serialize(new { connection = current.Connection, preset = selected?.Id, parameters = answers ?? new Dictionary<string,string>(), undo = selected == null, operation }), Encoding.UTF8, "application/json");
        using var response = await Commands.SendAsync(request, token);
        if (!response.IsSuccessStatusCode)
        {
            string reason = $"Смена маршрута не подтверждена (HTTP {(int)response.StatusCode}).";
            try {
                using var error = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync(token));
                if (error.RootElement.TryGetProperty("detail", out var detail) && detail.ValueKind == JsonValueKind.String &&
                    detail.GetString() is { Length: > 0 and <= 240 } text) reason = text;
            } catch (JsonException) { }
            throw new InvalidDataException(reason);
        }
        using var result = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync(token));
        long connection = result.RootElement.GetProperty("id").GetInt64();
        var envelope = result.RootElement.TryGetProperty("profile", out var signed) ? signed.Deserialize<Envelope>(Vault.Json) : null;
        if (envelope != null) {
            var next = Verify(device, envelope);
            if (next.Connection != connection || (selected != null && next.Presets?.Any(p => p.Active && p.Id == selected.Id) != true))
                throw new InvalidDataException("Панель не подтвердила выбранный маршрут.");
        }
        return (connection, envelope);
    }

    internal static Catalog VerifyCatalog(Identity d, Profile prior, Envelope envelope, string nonce)
    {
        byte[] bytes = Convert.FromBase64String(envelope.Payload);
        if (d.Envelope?.Key != envelope.Key || !Signed(envelope.Key, bytes, envelope.Signature))
            throw new CryptographicException("Не удалось подтвердить подпись каталога.");
        var catalog = JsonSerializer.Deserialize<Catalog>(bytes, Vault.Json);
        if (catalog == null || catalog.Kind != "preset-catalog" || catalog.Nonce != nonce ||
            catalog.Challenge != d.Challenge || catalog.Connection != prior.Connection || catalog.Presets == null)
            throw new InvalidDataException("Каталог относится к другому запросу или устройству.");
        return catalog;
    }

    internal static async Task<Identity?> Sync(Identity d, CancellationToken token = default)
    {
        string nonce = Nonce(16);
        Profile? prior = d.Envelope == null ? null : Verify(d, d.Envelope);
        if (d.PendingSelection > 0 && prior?.Connection == d.PendingSelection) {
            try {
                var confirmed = await SelectProfile(d, d.PendingSelection);
                if (confirmed != null) {
                    var updated = AcceptProfile(d, prior, confirmed);
                    if (Verify(d, confirmed).Connection != d.PendingSelection)
                        throw new InvalidDataException("Панель не подтвердила выбранное подключение.");
                    return updated;
                }
            } catch (SelectionDenied) {
                return d with { Envelope = null, TrustedKey = d.SigningKey, ProfileCache = null,
                    ProfileSignatures = null, PendingSelection = 0 };
            }
        }
        string url = d.Origin + "/api/portal/mobile/profile?catalog=true&orbita=true&nonce=" + nonce;
        if (prior is { Connection: > 0 }) url += "&cached_connection=" + prior.Connection;
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.Authorization = new("Bearer", d.Secret);
        using var r = await Http.SendAsync(req, token);
        if (r.StatusCode == HttpStatusCode.Unauthorized && d.SigningKey == null) return d;
        if (r.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.Gone && d.SigningKey is {} key)
        {
            string proof = $"vpn-panel-access/v1\n{d.Origin}\n{d.Challenge}\n{nonce}\n{(int)r.StatusCode}";
            if (r.Headers.TryGetValues("X-Panel-Access-Proof", out var values) &&
                Signed(key, Encoding.UTF8.GetBytes(proof), values.Single()))
                return r.StatusCode == HttpStatusCode.Gone ? d with { Envelope = null, TrustedKey = key, ProfileCache = null, ProfileSignatures = null, PendingSelection = 0 } : null;
        }
        if (r.StatusCode == HttpStatusCode.InternalServerError)
            throw await Failure(r);
        if (r.StatusCode == HttpStatusCode.ServiceUnavailable) {
            using var problem = JsonDocument.Parse(await r.Content.ReadAsByteArrayAsync(token));
            if (prior != null && problem.RootElement.TryGetProperty("catalog", out var item) &&
                item.Deserialize<Envelope>(Vault.Json) is {} receipt)
                throw new CatalogOnly(VerifyCatalog(d, prior, receipt, nonce));
            if (problem.RootElement.TryGetProperty("detail", out var detail) && detail.GetString() is string reason &&
                reason is "Нода подтверждает новый профиль" or "Ноды подтверждают изменение маршрута"
                    or "Подключение недоступно для этого клиента" or "Конфигурация временно недоступна")
                throw new IOException(reason + ".");
            throw await Failure(r);
        }
        r.EnsureSuccessStatusCode();
        var e = JsonSerializer.Deserialize<Envelope>(await r.Content.ReadAsByteArrayAsync(), Vault.Json)
            ?? throw new InvalidDataException();
        return AcceptProfile(d, prior, e);
    }

    internal static Identity AcceptProfile(Identity d, Profile? prior, Envelope e)
    {
        var next = Verify(d, e);
        if (prior != null && next.Issued < prior.Issued)
            throw new InvalidDataException("Получен устаревший профиль.");
        var cache = new Dictionary<long,string>(d.ProfileCache ?? new());
        if (next.Connection > 0) {
            cache.Remove(next.Connection);
            while (cache.Count >= 8) cache.Remove(cache.Keys.First());
            cache[next.Connection] = Encoding.UTF8.GetString(Convert.FromBase64String(e.Payload));
        }
        var signatures = new Dictionary<long,string>(d.ProfileSignatures ?? new());
        foreach (long id in signatures.Keys.Except(cache.Keys).ToArray()) signatures.Remove(id);
        if (next.Connection > 0) signatures[next.Connection] = e.Signature;
        return d with { Envelope = e, ProfileCache = cache, ProfileSignatures = signatures, PendingSelection = 0 };
    }
}
