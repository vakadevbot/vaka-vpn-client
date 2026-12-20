using System.Windows;
using System.Windows.Media;

namespace VakaVPN;

public partial class MainWindow
{
    private readonly System.Windows.Threading.DispatcherTimer networkClock = new() { Interval = TimeSpan.FromSeconds(1) };
    private bool directFailed, directBusy, checkingPaused;
    private string? directReport;
    private DateTime nextDirect;
    private int networkEpoch;

    private async void NetworkTick()
    {
        if (!IsVisible || exiting || profile == null || !Hero.IsVisible) return;
        if (tunnelVerified || !targetOn) directReport = null;
        if (!CanProbe || stopping) {
            directFailed = false;
            nextDirect = DateTime.MinValue;
            RenderNetwork(false, targetOn && failures >= 2 && !tunnelVerified && !stopping);
            return;
        }
        if (!directBusy && DateTime.UtcNow >= nextDirect) {
            int generation = intentGeneration, epoch = networkEpoch;
            directBusy = true;
            RenderNetwork(directFailed, false);
            try {
                bool online = await TunnelInternet.DirectAvailable();
                if (generation != intentGeneration || epoch != networkEpoch || !CanProbe || exiting) return;
                directFailed = !online;
                nextDirect = DateTime.UtcNow.AddSeconds(15);
            } catch (Exception ex) {
                ClientJournal.Record("Проверка интернета прервана · " + ex.Message);
                nextDirect = DateTime.UtcNow.AddSeconds(15);
            } finally { directBusy = false; }
        }
        RenderNetwork(directFailed, false);
    }

    private void RenderNetwork(bool offline, bool tunnel)
    {
        NetworkCard.Visibility = Visible(offline || tunnel || checkingPaused || directReport != null);
        if (!NetworkCard.IsVisible) return;
        NetworkCard.Background = new SolidColorBrush(offline ? Color.FromRgb(40,32,28) : Color.FromRgb(38,32,47));
        NetworkCard.BorderBrush = new SolidColorBrush(offline ? Color.FromRgb(117,81,48) : Color.FromRgb(94,71,121));
        NetworkTitle.Foreground = NetworkCheck.Foreground = new SolidColorBrush(
            offline ? Color.FromRgb(255,191,110) : Color.FromRgb(215,180,255));
        NetworkTitle.Text = offline ? "Нет интернета даже без VPN" : checkingPaused ? "Проверяем сеть…" : directReport != null ? "Результат проверки" : "Через VPN нет интернета";
        NetworkDetail.Text = offline ? "Проверьте подключение к сети или смените сеть."
            : checkingPaused ? "После проверки VPN восстановится автоматически."
            : directReport ?? "Чтобы проверить саму сеть, нужно временно отключить VPN.";
        NetworkCheck.Content = offline ? "Проверить снова" : "Проверить без VPN";
        NetworkCheck.IsEnabled = !checkingPaused && !directBusy;
        NetworkHint.Text = checkingPaused || directBusy ? "Проверяем…" : offline
            ? $"Повтор через {Math.Max(0, Math.Ceiling((nextDirect-DateTime.UtcNow).TotalSeconds))} с" : directReport == null ? "Сеть не проверена" : "";
    }

    private async void CheckNetwork(object sender, RoutedEventArgs args)
    {
        if (directFailed) { nextDirect = DateTime.MinValue; NetworkTick(); return; }
        if (!targetOn || checkingPaused || (failures < 2 && directReport == null)) return;
        checkingPaused = true;
        try { await PauseAndProbe(null); }
        finally { checkingPaused = false; NetworkTick(); }
    }
}
