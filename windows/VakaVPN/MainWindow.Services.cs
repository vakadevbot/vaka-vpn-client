using System.Diagnostics;
using System.Net.Http;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using W = System.Windows.Controls;

namespace VakaVPN;

public partial class MainWindow
{
    private static readonly HttpClient probes = new(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false })
        { Timeout = TimeSpan.FromSeconds(5), MaxResponseContentBufferSize = 131072 };
    private sealed record ProbeResult(string Text, Brush Color,string Path="");
    private static readonly ProbeResult Waiting = new("Ещё не проверено", Brushes.Gray);
    private static readonly ProbeResult Checking = new("Проверяем…", Brushes.Goldenrod);
    private readonly Dictionary<string, ProbeResult> serviceResults = new();
    private readonly Dictionary<string, Task<BitmapSource?>> serviceIcons = new();
    private readonly SemaphoreSlim iconSlots = new(3);
    private Panel.CheckService[]? drawnServices;
    private long? lastServicesCheck;
    private bool enteringServices = true, probing;

    private static bool ValidSite(string url, out Uri site) =>
        Uri.TryCreate(url, UriKind.Absolute, out site!) && site.Scheme == "https" && site.UserInfo.Length == 0;

    private async Task<BitmapSource?> GetSiteIcon(Uri site)
    {
        await iconSlots.WaitAsync();
        try {
            using var bundled = typeof(MainWindow).Assembly.GetManifestResourceStream("VakaVPN.sites." + site.IdnHost + ".png");
            using var remote = bundled == null ? new MemoryStream(await probes.GetByteArrayAsync(new Uri(site,"/favicon.ico"))) : null;
            var bitmap = new BitmapImage();
            bitmap.BeginInit();
            bitmap.CacheOption = BitmapCacheOption.OnLoad;
            bitmap.DecodePixelWidth = 40;
            bitmap.StreamSource = bundled ?? remote!;
            bitmap.EndInit();
            bitmap.Freeze();
            return bitmap;
        } catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or IOException or FormatException or NotSupportedException or ArgumentException or System.Runtime.InteropServices.COMException) { return null; }
        finally { iconSlots.Release(); }
    }

    private async Task FillSiteIcon(W.Grid box, string url)
    {
        if (!ValidSite(url, out var site)) return;
        if (!serviceIcons.TryGetValue(site.Authority, out var task))
            serviceIcons[site.Authority] = task = GetSiteIcon(site);
        if (await task is {} image) {
            box.Children.Clear();
            box.Children.Add(new W.Image { Source=image, Stretch=Stretch.Uniform });
        }
    }

    private CheckPath? checkedPath;
    private long checkGeneration;
    private void ResetServiceChecks(CheckPath? path)
    {
        checkedPath = path;
        checkGeneration++;
        probing = false;
        serviceResults.Clear();
        lastServicesCheck = null;
        drawnServices = null;
    }

    private void RestoreChecks(ScreenCache cache)
    {
        if (cache.Path != CheckPath.From(profile, state.Session) || cache.Results == null || cache.Checked == null) return;
        checkedPath = cache.Path;
        foreach (var (url, item) in cache.Results)
            serviceResults[url] = new(item.Text, item.Text.StartsWith("Доступен") ? Brushes.MediumSeaGreen :
                item.Text.StartsWith("Ответ HTTP 4") ? Brushes.Goldenrod : Brushes.LightCoral, item.Path);
        var age = DateTimeOffset.UtcNow - cache.Checked.Value;
        if (age >= TimeSpan.Zero && age < TimeSpan.FromMinutes(15))
            lastServicesCheck = Stopwatch.GetTimestamp() - (long)(age.TotalSeconds * Stopwatch.Frequency);
    }

    private void DrawServices()
    {
        var path = CheckPath.From(profile, state.Session);
        if (checkedPath != path) ResetServiceChecks(path);
        var services = workspace?.Services ?? [];
        bool needsCheck = services.Any(s => !serviceResults.ContainsKey(s.Url)) ||
            (enteringServices && (lastServicesCheck == null || Stopwatch.GetElapsedTime(lastServicesCheck.Value) >= TimeSpan.FromMinutes(15)));
        if (services.Length>0 && IsVisible) {
            enteringServices=false;
            if (needsCheck && !probing) { _ = RunServiceChecks(services); return; }
        }
        if (drawnServices != null && drawnServices.SequenceEqual(services)) return;
        drawnServices = services;
        ServiceRows.Children.Clear();
        foreach (var service in services) {
            var result=serviceResults.GetValueOrDefault(service.Url,Waiting);
            var row=new W.DockPanel { Margin=new Thickness(0,8,0,8), LastChildFill=true };
            var box=new W.Grid { Width=24, Height=24, Margin=new Thickness(0,0,10,0) };
            box.Children.Add(new W.TextBlock { Text=service.Name.Length>0?System.Globalization.StringInfo.GetNextTextElement(service.Name):"•", HorizontalAlignment=HorizontalAlignment.Center });
            row.Children.Add(box);
            _=FillSiteIcon(box,service.Url);
            var value=new W.TextBlock { Text=result.Text, VerticalAlignment=VerticalAlignment.Center, Margin=new Thickness(6,0,0,0), FontSize=12 };
            var side=new W.StackPanel{MaxWidth=152,HorizontalAlignment=HorizontalAlignment.Right};
            var status=new W.StackPanel{Orientation=W.Orientation.Horizontal,HorizontalAlignment=HorizontalAlignment.Right};side.Children.Add(status);
            W.DockPanel.SetDock(side,W.Dock.Right);row.Children.Add(side);
            var dot=new System.Windows.Shapes.Ellipse { Width=9,Height=9,Fill=result.Color };
            status.Children.Add(dot);status.Children.Add(value);
            side.Children.Add(new W.TextBlock{Text=result.Path,FontSize=11,Foreground=Brushes.Silver,TextWrapping=TextWrapping.Wrap,TextAlignment=TextAlignment.Right});
            var identity=new W.StackPanel{VerticalAlignment=VerticalAlignment.Center};
            identity.Children.Add(new W.TextBlock { Text=service.Name,VerticalAlignment=VerticalAlignment.Center,TextTrimming=TextTrimming.CharacterEllipsis });
            identity.Children.Add(new W.TextBlock{Text=ValidSite(service.Url,out var site)?site.IdnHost:"",FontSize=11,Foreground=Brushes.Silver,TextTrimming=TextTrimming.CharacterEllipsis});row.Children.Add(identity);
            ServiceRows.Children.Add(row);
        }
        if (services.Length == 0) ServiceRows.Children.Add(new W.TextBlock { Text = "Список сервисов пока пуст" });
        RunChecks.IsEnabled = !probing && services.Length > 0;
        RunChecks.Content = probing ? "Проверяем…" : "Проверить доступность";
    }

    private async void CheckServices(object sender, RoutedEventArgs e)
    {
        if (workspace?.Services is {Length:>0} services) await RunServiceChecks(services);
    }

    private async Task RunServiceChecks(Panel.CheckService[] services)
    {
        if(probing)return;
        var path = CheckPath.From(profile, state.Session);
        if (checkedPath != path) ResetServiceChecks(path);
        long batch = ++checkGeneration;
        var owner = state.Device?.Challenge;
        var address = state.Address;
        bool Current() => batch == checkGeneration && path == CheckPath.From(profile, state.Session) && owner == state.Device?.Challenge && address == state.Address;
        probing=true;
        lastServicesCheck=Stopwatch.GetTimestamp();
        foreach(var service in services) serviceResults[service.Url]=Checking;
        drawnServices=null; DrawServices();
        using var limit=new SemaphoreSlim(4);
        try {
            await Task.WhenAll(services.Select(async service=>{
                await limit.WaitAsync();
                try {
                    if (!Current()) return;
                    if(!ValidSite(service.Url,out var site))throw new UriFormatException();
                    var result=await ServiceProbe.Run(site,profile);
                    if (!Current()) return;
                    int code=result.Code;
                    serviceResults[service.Url]=code is >=200 and <400
                        ?new($"Доступен · {result.Milliseconds} мс",Brushes.MediumSeaGreen,result.Path)
                        :new(code==0?"Недоступен":$"Ответ HTTP {code}",code is >=400 and <500 ? Brushes.Goldenrod : Brushes.LightCoral,result.Path);
                } catch(Exception ex) when(ex is HttpRequestException or TaskCanceledException or UriFormatException) {
                    if (!Current()) return;
                    serviceResults[service.Url]=new("Недоступен",Brushes.LightCoral);
                } finally {limit.Release();}
                drawnServices=null;
                if(page==2)DrawServices();
            }));
            if (Current() && state.Screens is {} cache)
                SaveScreens(cache with { Path = path, Checked = DateTimeOffset.UtcNow, Results = serviceResults
                    .Where(pair => services.Any(s => s.Url == pair.Key))
                    .ToDictionary(pair => pair.Key, pair => new CachedCheck(pair.Value.Text,pair.Value.Path)) });
        } finally {
            if (batch == checkGeneration) {
                probing=false;
                drawnServices=null;
                if(page==2)DrawServices();
            }
        }
    }
}
