using System.Diagnostics;
using System.Net;
using System.Net.Http;
using System.Windows;
using W = System.Windows.Controls;

namespace VakaVPN;
public partial class MainWindow
{
    private static readonly HttpClient probes = new(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false }) { Timeout = TimeSpan.FromSeconds(5) };
    private readonly Dictionary<string,string> serviceResults = new();
    private Panel.CheckService[]? drawnServices;
    private bool probing;
    private void DrawServices()
    {
        var services = workspace?.Services ?? [];
        if (drawnServices != null && drawnServices.SequenceEqual(services)) return;
        drawnServices = services;
        ServiceRows.Children.Clear();
        foreach (var service in services)
            DetailValue(ServiceRows, service.Name, serviceResults.GetValueOrDefault(service.Url, "Ещё не проверено"));
        if (services.Length == 0) ServiceRows.Children.Add(new W.TextBlock { Text = "Список сервисов пока пуст" });
        RunChecks.IsEnabled = !probing && services.Length > 0;
        RunChecks.Content = probing ? "Проверяем…" : "Проверить доступность";
    }

    private async void CheckServices(object sender, RoutedEventArgs e)
    {
        if (probing || workspace?.Services is not { Length: > 0 } services) return;
        probing = true;
        foreach (var service in services) serviceResults[service.Url] = "Проверяем…";
        drawnServices = null;
        DrawServices();
        using var limit = new SemaphoreSlim(4);
        try {
            await Task.WhenAll(services.Select(async service => {
                await limit.WaitAsync();
                try {
                    var url = new Uri(service.Url);
                    if (url.Scheme != Uri.UriSchemeHttps || url.UserInfo.Length != 0) throw new UriFormatException();
                    var timer = Stopwatch.StartNew();
                    using var response = await probes.GetAsync(url, HttpCompletionOption.ResponseHeadersRead);
                    int code = (int)response.StatusCode;
                    serviceResults[service.Url] = code is >= 200 and < 400 ? $"Доступен · {timer.ElapsedMilliseconds} мс" : $"Ответ HTTP {code}";
                } catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or UriFormatException) {
                    serviceResults[service.Url] = "Недоступен";
                } finally { limit.Release(); }
                drawnServices = null;
                DrawServices();
            }));
        } finally { probing = false; drawnServices = null; DrawServices(); }
    }
}
