using System.ComponentModel;
using System.ServiceProcess;
using System.Windows;
using System.Windows.Threading;
using Forms = System.Windows.Forms;

namespace VakaVPN;

public partial class MainWindow : Window
{
    private Saved state = Vault.Read();
    private Profile? profile;
    private readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromSeconds(5) };
    private readonly Forms.NotifyIcon tray = new() { Text = "VakaVPN" };
    private readonly SemaphoreSlim operation = new(1, 1);
    private CancellationTokenSource? polling;
    private bool busy, resetting, changingTunnel;
    private readonly Stopwatch sessionTime = new();
    private readonly DispatcherTimer seconds = new() { Interval = TimeSpan.FromSeconds(1) };
    private string health = "checking";
    private DateTime nextCheck, nextChannel, nextUpdate, retryAutoInstall;
    private Release? available;
    private bool checkingUpdate, installingUpdate;
    private const string Advice = "Если Вы не знаете новый адрес, пожалуйста, ничего не трогайте. Свяжитесь с администратором или дождитесь обновления";

    public MainWindow()
    {
        InitializeComponent();
        SourceInitialized += (_, _) => WindowFrame.Apply(this);
        Orbit.Action.Click += Toggle;
        SizeChanged += (_, _) => {
            bool compact = ActualWidth < 630;
            System.Windows.Controls.Grid.SetColumn(Orbit, compact ? 0 : 1);
            System.Windows.Controls.Grid.SetColumnSpan(Orbit, compact ? 2 : 1);
            System.Windows.Controls.Grid.SetColumnSpan(Copy, compact ? 2 : 1);
            System.Windows.Controls.Grid.SetRow(Orbit, compact ? 1 : 0);
            Orbit.Height = compact ? 276 : 318;
        };
        seconds.Tick += (_, _) => DisplayElapsed();
        if (state.Device is { Envelope: not null } d) profile = Panel.Verify(d, d.Envelope);
        InstalledVersion.Text = $"VakaVPN · Версия {typeof(MainWindow).Assembly.GetName().Version!.ToString(3)}";
        Suggested.Content = $"Использовать «{Environment.MachineName}»";
        tray.Icon = System.Drawing.Icon.ExtractAssociatedIcon(Environment.ProcessPath!) ?? System.Drawing.SystemIcons.Application;
        tray.DoubleClick += (_, _) => { Show(); WindowState = WindowState.Normal; Activate(); };
        StateChanged += (_, _) => { if (WindowState == WindowState.Minimized) { tray.Visible = true; Hide(); } };
        Closed += (_, _) => { timer.Stop(); seconds.Stop(); tray.Dispose(); };
        Auto.IsChecked = state.AutoInstall;
        Loaded += async (_, _) => { timer.Start(); await Task.WhenAll(Refresh(),CheckUpdates(false)); };
        timer.Tick += async (_, _) => {
            if (resetting) return;
            if (DateTime.UtcNow >= nextUpdate) await CheckUpdates(false);
            if (state.AutoInstall && available != null && !busy && !installingUpdate && DateTime.UtcNow >= retryAutoInstall)
                await ApplyUpdate();
            if (DateTime.UtcNow >= nextCheck) await Refresh(); else if (!busy) Draw();
        };
        Draw();
    }

    private static Visibility Visible(bool show) => show ? Visibility.Visible : Visibility.Collapsed;
    private void Save(Saved next) { Vault.Save(next); state = next; }
    private bool entryApplyPaused;
    private async void RetryEntry(object sender, RoutedEventArgs args) { entryApplyPaused = false; await Refresh(); }
    private void DismissEntry(object sender, RoutedEventArgs args) {
        Save(state with { EntryNotice = null });
        Draw();
    }

    private void Draw()
    {
        EntryBanner.Visibility = Visible(state.Device != null && (state.EntryNotice != null || state.ApplyEntry));
        RetryEntryButton.Visibility = Visible(state.ApplyEntry && entryApplyPaused);
        EntryMessage.Text = state.EntryNotice ?? "Требуется применить новый вход.";
        bool warning = health is "down" or "trust";
        Warning.Visibility = Visible(warning);
        WarningTitle.Text = health == "trust" ? "Проверьте адрес кабинета" : "Панель управления недоступна";
        WarningBody.Text = health == "trust" ? "Ключ кабинета изменился. Свяжитесь с администратором перед новой привязкой." : Advice;
        Setup.Visibility = Visible(!warning && state.Device == null);
        Pending.Visibility = Visible(!warning && state.Device != null && profile == null);
        PairCode.Text = state.Device?.Challenge[..8].ToUpperInvariant() ?? "";
        PairDevice.Text = state.Device?.Name ?? "";
        var status = Amnezia.Status();
        bool active = Amnezia.IsActive(status);
        Connection.Visibility = Visible(profile != null || active);
        Account.Text = profile?.Account ?? "";
        Device.Text = profile?.Device ?? "Подключение Windows";
        bool engine = Amnezia.EngineInstalled;
        bool on = status == ServiceControllerStatus.Running && !changingTunnel;
        bool transition = changingTunnel || status is ServiceControllerStatus.StartPending or ServiceControllerStatus.StopPending;
        Orbit.Update(transition, on);
        ConnectionStatus.Text = transition ? (active ? "Переключение VPN" : "Подключение VPN")
            : on ? "VPN подключён" : "VPN выключен";
        if (!on) { sessionTime.Reset(); seconds.Stop(); }
        Duration.Text = on ? "Туннель активен" : transition ? "Ожидаем службу туннеля"
            : active ? $"Состояние службы · {status}" : "Готов к подключению";
        DisplayElapsed();
        Protocol.Text = profile == null ? "AmneziaWG" : $"AmneziaWG {profile.Protocol}";
        Route.Text = profile?.Route is { Length: > 0 } route ? string.Join(" → ", route) : "По профилю кабинета";
        if (!engine && profile != null && !active) Duration.Text = "Первое подключение потребует разрешения Windows.";
        Orbit.Action.Content = active ? "Отключить VPN" : "Подключить VPN";
        Orbit.Action.IsEnabled = !changingTunnel && (active || profile != null);
        ResetBinding.Visibility = Visible(state.Device != null);
        var entries = profile?.Relays ?? [];
        Entries.Visibility = Visible(entries.Length > 0);
        Entries.IsEnabled = !busy && !active;
        string[] labels = ["Основной вход", .. entries.Select((_, i) => $"Резервный вход {i + 1}")];
        if (!Entries.Items.Cast<string>().SequenceEqual(labels)) {
            int index = Math.Clamp(Entries.SelectedIndex, 0, labels.Length - 1);
            Entries.ItemsSource = labels; Entries.SelectedIndex = index;
        }
    }

    internal async Task Run(Func<Task> action, bool wait = false)
    {
        if (installingUpdate) return;
        if (wait) await operation.WaitAsync();
        else if (!operation.Wait(0)) return;
        busy = true;
        try { Message.Text = ""; await action(); }
        catch (Win32Exception e) when (e.NativeErrorCode == 1223) { Message.Text = "Действие отменено."; }
        catch (Exception e) { Message.Text = e is InvalidDataException or IOException or CryptographicException ? e.Message : "Не удалось выполнить действие. Повторите попытку."; }
        finally { busy = false; operation.Release(); Draw(); }
    }

    private async Task Refresh() => await Run(async () => {
        using var source = new CancellationTokenSource();
        polling = source;
        try { await Refresh(source.Token); }
        catch (OperationCanceledException) when (source.IsCancellationRequested) { }
        finally { polling = null; }
    });

    private async Task Refresh(CancellationToken token) {
        var before = health;
        nextCheck = DateTime.UtcNow.AddSeconds(state.Device is { Envelope: null } ? 5 : 60);
        if (DateTime.UtcNow >= nextChannel) {
            nextChannel = DateTime.UtcNow.AddMinutes(5);
            try { if (await Panel.ChannelUpdate(state.Channel.Revision, token) is {} channel) Save(state with { Channel = channel }); }
            catch (Exception e) when (e is HttpRequestException or TaskCanceledException or JsonException or InvalidDataException) { }
        }
        token.ThrowIfCancellationRequested();
        var d = state.Device;
        try {
            await Panel.Check(state.Address, d?.Envelope?.Key, token);
            token.ThrowIfCancellationRequested();
            if (d != null && d.Origin != state.Address) {
                if (d.Envelope == null) d = null;
                else d = d with { Origin = state.Address };
                Save(state with { Device = d });
            }
            health = "up";
        }
        catch (CryptographicException) { health = "trust"; return; }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException or InvalidDataException or JsonException) {
            token.ThrowIfCancellationRequested();
            health = "down";
            if (before != "down" && WindowState == WindowState.Minimized) tray.ShowBalloonTip(5000, "VakaVPN", "Панель управления недоступна", Forms.ToolTipIcon.Warning);
            return;
        }
        if (d == null) return;
        if (d.Envelope == null && DateTimeOffset.UtcNow.ToUnixTimeSeconds() - d.Created >= 600) {
            Save(state with { Device = null, EntryNotice = null, ApplyEntry = false }); Message.Text = "Срок привязки истёк. Откройте кабинет ещё раз."; return;
        }
        var updated = await Panel.Sync(d, token);
        token.ThrowIfCancellationRequested();
        if (updated != d) {
            if (updated == null && Amnezia.Status() != null)
                await Task.Run(() => Amnezia.Request("--forget"));
            var previous = profile;
            profile = updated?.Envelope is {} env ? Panel.Verify(updated!, env) : null;
            bool changed = previous != null && !string.IsNullOrEmpty(profile?.EntryRevision)
                && previous.EntryRevision != profile.EntryRevision;
            Save(state with { Device = updated, EntryNotice = updated == null ? null : changed ? profile!.EntryMessage : state.EntryNotice,
                ApplyEntry = updated != null && (state.ApplyEntry || changed && Amnezia.IsActive(Amnezia.Status())) });
            if (updated == null) Message.Text = "Кабинет подтвердил отзыв доступа.";
        }
        if (state.ApplyEntry && !entryApplyPaused) {
            entryApplyPaused = true;
            // The helper always reads the verified, DPAPI-protected profile.
            if (Amnezia.IsActive(Amnezia.Status())) await Task.Run(() => Amnezia.Request("--connect", 0));
            Save(state with { ApplyEntry = false });
            entryApplyPaused = false;
        }
    }

    private static void Browse(Uri link) => Process.Start(new ProcessStartInfo(link.AbsoluteUri) { UseShellExecute = true });
    private void UseSuggested(object s, RoutedEventArgs e) => DeviceName.Text = Environment.MachineName;
    private async void Pair(object s, RoutedEventArgs e) => await Run(() => {
        if (state.Device != null) return Task.CompletedTask;
        var d = Panel.NewDevice(DeviceName.Text, state.Address);
        Save(state with { Device = d }); Browse(Panel.Pairing(d)); nextCheck = DateTime.MinValue; return Task.CompletedTask;
    }, wait: true);
    private void Reopen(object s, RoutedEventArgs e) { if (state.Device != null) Browse(Panel.Pairing(state.Device)); }
    private async void Retry(object s, RoutedEventArgs e) => await Refresh();
    private void OpenSettings(object s, RoutedEventArgs e) {
        Settings.Visibility = Visible(Settings.Visibility != Visibility.Visible); Address.Text = state.Address;
        if (Settings.Visibility == Visibility.Visible) Address.Focus();
    }
    private async void SetAddress(string? custom)
    {
        await Run(async () => {
            var url = custom == null ? state.Channel.Origin : Panel.Origin(custom);
            await Panel.Check(url, state.Device?.Envelope?.Key);
            if (state.Device is { Envelope: null } d && url != d.Origin) Save(state with { Device = null, EntryNotice = null, ApplyEntry = false });
            Save(state with { Override = custom == null ? null : url }); Settings.Visibility = Visibility.Collapsed; nextCheck = DateTime.MinValue;
        });
        if (nextCheck == DateTime.MinValue) await Refresh();
    }
    private void ChangeAddress(object s, RoutedEventArgs e) => SetAddress(Address.Text);
    private void DefaultAddress(object s, RoutedEventArgs e) => SetAddress(null);
    private async void ManualUpdate(object s, RoutedEventArgs e) => await CheckUpdates(true);
    private void AutoChanged(object s, RoutedEventArgs e)
    {
        Save(state with { AutoInstall = Auto.IsChecked == true });
        nextUpdate = DateTime.MinValue;
    }

    private async Task CheckUpdates(bool manual)
    {
        if (checkingUpdate || installingUpdate) return;
        checkingUpdate = true; nextUpdate = DateTime.UtcNow.AddHours(4);
        try {
            if (manual) UpdateNote.Text = "Проверяем GitHub…";
            VakaVPN.Updates.Cleanup();
            available = await VakaVPN.Updates.Latest();
            InstallUpdateButton.Visibility = Visible(available != null);
            UpdateNote.Text = available == null ? "Установлена последняя версия." : "Обновление готово к загрузке.";
            if (available != null) {
                InstallUpdateButton.Content = "Установить VakaVPN " + available.Asset.Version;
                if (state.AutoInstall && !busy) await ApplyUpdate();
            }
        } catch { if (manual) UpdateNote.Text = "Не удалось получить подтверждённое обновление с GitHub."; }
        finally { checkingUpdate = false; }
    }

    private async void InstallUpdate(object s, RoutedEventArgs e) => await ApplyUpdate();
    private async Task ApplyUpdate()
    {
        if (available == null || installingUpdate || resetting) return;
        installingUpdate = true; InstallUpdateButton.IsEnabled = false;
        retryAutoInstall = DateTime.UtcNow.AddHours(4);
        try {
            Message.Text = "Скачиваем и проверяем обновление…";
            await VakaVPN.Updates.Begin(available);
            Close();
        } catch (UnauthorizedAccessException) { Message.Text = "Запустите VakaVPN без повышения прав из доступной для записи папки."; }
        catch { Message.Text = "Установка обновления не завершена. Повторите попытку."; }
        finally { installingUpdate = false; InstallUpdateButton.IsEnabled = true; }
    }
    private async void Reset(object s, RoutedEventArgs e)
    {
        if (state.Device is not {} device || resetting || installingUpdate) return;
        resetting = true;
        try {
            if (new BindingDialog(this, device.Name, device.Envelope == null).ShowDialog() != true) return;
            polling?.Cancel();
            Message.Text = "Сбрасываем привязку…";
            await Run(async () => {
                if (state.Device?.Challenge != device.Challenge) return;
                if (Amnezia.Status() != null) await Task.Run(() => Amnezia.Request("--forget"));
                Save(state with { Device = null, EntryNotice = null, ApplyEntry = false });
                profile = null;
                DeviceName.Text = device.Name;
                Settings.Visibility = Visibility.Collapsed;
                health = "checking";
                nextCheck = DateTime.MinValue;
                Message.Text = "Привязка сброшена. Подтвердите имя устройства для нового кода.";
            }, wait: true);
            if (Setup.IsVisible) DeviceName.Focus();
        } finally { resetting = false; }
    }
    private void DisplayElapsed()
    {
        if (sessionTime.IsRunning) Duration.Text = sessionTime.Elapsed.ToString(@"hh\:mm\:ss");
    }

    private async void Toggle(object s, RoutedEventArgs e)
    {
        if (changingTunnel) return;
        bool up = Amnezia.IsActive(Amnezia.Status());
        int index = Math.Max(0, Entries.SelectedIndex);
        changingTunnel = true;
        Draw();
        try {
            await Run(async () => {
                if (Amnezia.IsActive(Amnezia.Status()) != up) return;
                await Task.Run(() => Amnezia.Request(up ? "--disconnect" : "--connect", index));
            }, wait: true);
        }
        finally {
            changingTunnel = false;
            Draw();
            if (!up && Amnezia.Status() == ServiceControllerStatus.Running) {
                sessionTime.Restart();
                seconds.Start();
                DisplayElapsed();
            }
        }
    }
}
