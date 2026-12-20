using System.Net.NetworkInformation;
using System.Windows;

namespace VakaVPN;

public partial class MainWindow
{
    private readonly DeviceProbeSchedule probeSchedule = new();
    private CancellationTokenSource? activeProbe;
    private bool automaticProbe;

    private void NetworkChanged(object? sender, EventArgs args)
    {
        if (Dispatcher.HasShutdownStarted) return;
        Dispatcher.InvokeAsync(() => {
            if (exiting || !ObserveNetwork()) return;
            nextCheck = DateTime.MinValue;
            if (IsVisible) _ = Refresh();
        });
    }

    private bool ObserveNetwork()
    {
        if (!probeSchedule.ChangeNetwork(DeviceProbeSchedule.CurrentNetwork())) return false;
        activeProbe?.Cancel();
        workspaceVersion = null;
        directFailed = false;
        nextDirect = DateTime.MinValue;
        networkEpoch++;
        return true;
    }

    private static bool SelectableHere(Panel.ConnectionItem row) => row.Selectable;

    private bool HealthyHere(Panel.ConnectionItem row) =>
        row.Available != false && (!row.ProbeExpiresAt.HasValue || state.Device is {} d &&
            probeSchedule.Checked(d.Challenge, row, DateTimeOffset.UtcNow).HasValue);

    private bool CanProbe => !exiting && !resetting && !targetOn && !changingTunnel &&
        selectionBinding == null && !installingUpdate && !Amnezia.IsActive(Amnezia.Status());

    private void StartAutomaticProbe(Identity device, Panel.Workspace? view)
    {
        ObserveNetwork();
        if (activeProbe != null || !IsVisible || state.Device?.Challenge != device.Challenge ||
            view?.Device == null || view.Connections == null || !CanProbe) return;
        var now = DateTimeOffset.UtcNow;
        foreach (var row in view.Connections) {
            if (row.Status != "Active" || !row.ProbeConfirmable || !row.ProbeAvailable || HealthyHere(row)) continue;
            if (!probeSchedule.Start(device.Challenge, row.Id, now, manual:false)) continue;
            _ = ProbeConnection(row, automatic:true);
            break;
        }
    }

    private async Task PauseAndProbe(Panel.ConnectionItem? connection)
    {
        if (changingTunnel || resetting || installingUpdate || selectionBinding != null ||
            profile is not {} original || state.Device is not {} device || switchOperation.HasValue) return;
        int generation = intentGeneration;
        string name = connection?.Name ?? "Доступ в интернет без VPN";
        if (NoticeDialog.PauseForProbe(this, name).ShowDialog() != true) return;
        polling?.Cancel();
        string? report = null;
        await Run(async () => {
            if (generation != intentGeneration || manualOff || exiting || resetting || changingTunnel || selectionBinding != null ||
                state.Device?.Challenge != device.Challenge || profile?.Connection != original.Connection ||
                !Amnezia.IsActive(Amnezia.Status())) return;
            int index = Amnezia.PreparedEntryIndex(original) ?? selectedEntryIndex;
            changingTunnel = true;
            Message.Text = "Временно отключаем VPN…";
            try {
                await Task.Run(() => Amnezia.Request("--disconnect"));
                if (Amnezia.IsActive(Amnezia.Status())) return;
                if (connection != null) await ProbeConnection(connection, pausedResult: text => report = text);
                else {
                    Message.Text = "Проверяем интернет без VPN…";
                    report = await TunnelInternet.DirectAvailable()
                        ? "Без VPN интернет работает. Проверьте другой маршрут."
                        : "Нет интернета даже без VPN. Проверьте подключение к сети.";
                }
            } finally {
                try {
                    if (generation == intentGeneration && !manualOff && !exiting && !resetting && state.Device?.Challenge == device.Challenge &&
                        profile?.Connection == original.Connection && !Amnezia.IsActive(Amnezia.Status())) {
                        Message.Text = "Восстанавливаем VPN…";
                        TunnelIntent(true);
                        await StartServiceIfWanted(() => Amnezia.Request("--connect", index));
                    }
                } catch (Exception e) {
                    report = (report ?? "Проверка прервана.") + "\n\nНе удалось восстановить VPN: " + e.Message;
                    ClientJournal.Record(report);
                } finally {
                    changingTunnel = false;
                }
            }
        }, wait: true);
        if (connection == null && !manualOff && report != null) { directReport = report; Message.Text = ""; }
        else if (connection != null && report != null && IsVisible) NoticeDialog.ForProbe(this, name, report, false).ShowDialog();
    }

    private async Task ProbeConnection(Panel.ConnectionItem connection, bool automatic = false,
        Action<string>? pausedResult = null)
    {
        if (state.Device is not {} device || workspace?.Device is not {} deviceId || !connection.ProbeAvailable) return;
        if (activeProbe != null) {
            if (automatic || !automaticProbe) return;
            activeProbe.Cancel();
        }
        bool ready() => pausedResult == null ? CanProbe :
            !exiting && !resetting && !installingUpdate && !Amnezia.IsActive(Amnezia.Status());
        if (!ready()) {
            if (!automatic && pausedResult == null && Amnezia.IsActive(Amnezia.Status()))
                await PauseAndProbe(connection);
            return;
        }
        ObserveNetwork();
        if (!automatic) probeSchedule.Start(device.Challenge, connection.Id, DateTimeOffset.UtcNow, manual:true);
        using var source = new CancellationTokenSource();
        var token = source.Token;
        activeProbe = source;
        automaticProbe = automatic;
        probingConnection = connection.Id;
        bool current() => !token.IsCancellationRequested && state.Device?.Challenge == device.Challenge &&
            workspace?.Device == deviceId && ready();
        string? measured = null;
        long expires = 0;
        DateTimeOffset checkedAt = default;
        string result;
        Draw();
        NoticeDialog? live = null;
        string stages = "TCP ◌ · TLS ◌ · HTTPS ◌";
        var animation = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromMilliseconds(100) };
        int frame=0;
        if (!automatic && IsVisible) {
            live = NoticeDialog.ForProbe(this,connection.Name,stages,false);
            live.Confirm.Visibility = Visibility.Collapsed;
            live.Show();
            animation.Tick += (_,_) => live.Body.Text = stages.Replace('◌',"◐◓◑◒"[frame++%4]);
            animation.Start();
        }
        try {
            var profile = await Panel.ProbeProfile(device, connection.Id, token);
            if (!current()) return;
            var test = await Amnezia.ProbeConnection(profile.Protocol, profile.Config, token, new Progress<string>(text => stages=text));
            ObserveNetwork();
            if (!current()) return;
            measured = result = test.Message;
            checkedAt = DateTimeOffset.Now;
            if (test.HttpsVerified && connection.ProbeConfirmable && !string.IsNullOrEmpty(profile.Receipt)
                && probeSchedule.Network.Length > 0) {
                expires = await Panel.ConfirmProbe(device, connection.Id, profile.Receipt, token);
                var fresh = await ReadDevice(device, token);
                ObserveNetwork();
                if (!current() || fresh?.Device != deviceId) return;
                workspace = fresh;
                if (expires > checkedAt.ToUnixTimeSeconds() && fresh.Connections?.FirstOrDefault(c => c.Id == connection.Id) is {} updated
                    && updated.Selectable) {
                    probeSchedule.Verified(device.Challenge, updated.Id, expires, checkedAt);
                    result += $"\n\nПроверено в {checkedAt:HH:mm}";
                } else expires = 0;
            }
        } catch (OperationCanceledException) when (token.IsCancellationRequested) { return; }
        catch (Exception e) {
            expires = 0;
            result = measured == null ? "Проверка не завершена: " + e.Message :
                measured + "\n\nНе удалось подтвердить доступ в панели: " + e.Message;
        } finally {
            animation.Stop();
            if (live?.IsVisible == true) live.Close();
            if (ReferenceEquals(activeProbe, source)) {
                activeProbe = null;
                automaticProbe = false;
                probingConnection = null;
                workspaceVersion = null;
                Draw();
            }
        }
        if (!current()) return;
        ClientJournal.Record($"Проверка подключения {connection.Id} · {result.Replace("\n\n", " | ").Replace('\n', ' ')}");
        if (pausedResult != null) {
            pausedResult(result);
            return;
        }
        if (automatic || !IsVisible) return;
        Message.Text = result;
        bool mayConnect =
            workspace?.Connections?.FirstOrDefault(c => c.Id == connection.Id) is {} verified && SelectableHere(verified);
        var dialog = NoticeDialog.ForProbe(this, connection.Name, result, mayConnect);
        if (dialog.ShowDialog() != true || !mayConnect) return;
        ObserveNetwork();
        if (!current() ||
            workspace?.Connections?.FirstOrDefault(c => c.Id == connection.Id) is not {} chosen || !SelectableHere(chosen)) {
            Message.Text = "Условия подключения изменились. Повторите проверку.";
            return;
        }
        await ChooseConnection(workspace, chosen, connect:true);
    }
}
