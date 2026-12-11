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
        return true;
    }

    private bool SelectableHere(Panel.ConnectionItem row) =>
        row.Selectable && (!row.ProbeExpiresAt.HasValue || state.Device is {} d &&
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
            if (row.Status != "Active" || !row.ProbeConfirmable || !row.ProbeAvailable || SelectableHere(row)) continue;
            if (!probeSchedule.Start(device.Challenge, row.Id, now, manual:false)) continue;
            _ = ProbeConnection(row, automatic:true);
            break;
        }
    }

    private async Task ProbeConnection(Panel.ConnectionItem connection, bool automatic = false)
    {
        if (state.Device is not {} device || workspace?.Device is not {} deviceId || !connection.ProbeAvailable) return;
        if (activeProbe != null) {
            if (automatic || !automaticProbe) return;
            activeProbe.Cancel();
        }
        if (!CanProbe) {
            if (!automatic) new NoticeDialog(this, connection.Name, "Проверка с текущей сети доступна при выключенном VPN.", false).ShowDialog();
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
            workspace?.Device == deviceId && CanProbe;
        string? measured = null;
        long expires = 0;
        DateTimeOffset checkedAt = default;
        string result;
        Draw();
        if (!automatic) Message.Text = "Проверяем TCP, TLS и HTTPS через выбранное подключение…";
        try {
            var profile = await Panel.ProbeProfile(device, connection.Id, token);
            if (!current()) return;
            var test = await Amnezia.ProbeConnection(profile.Protocol, profile.Config, token);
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
        if (automatic || !IsVisible) return;
        Message.Text = result;
        bool mayConnect = expires > DateTimeOffset.UtcNow.ToUnixTimeSeconds() &&
            workspace?.Connections?.FirstOrDefault(c => c.Id == connection.Id) is {} verified && SelectableHere(verified);
        var dialog = NoticeDialog.ForProbe(this, connection.Name, result, mayConnect);
        if (dialog.ShowDialog() != true || !mayConnect) return;
        ObserveNetwork();
        if (DateTimeOffset.UtcNow.ToUnixTimeSeconds() >= expires || !current() ||
            workspace?.Connections?.FirstOrDefault(c => c.Id == connection.Id) is not {} chosen || !SelectableHere(chosen)) {
            Message.Text = "Условия подключения изменились. Повторите проверку.";
            return;
        }
        await ChooseConnection(workspace, chosen, connect:true);
    }
}
