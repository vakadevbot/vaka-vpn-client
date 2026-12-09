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
    private Panel.Workspace? workspace;
    private bool choosingConnection;
    private string? workspaceVersion;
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
        SourceInitialized += (_, _) => {
            WindowFrame.Apply(this);
            WindowActivation.Listen(this);
        };
        Orbit.Action.Click += Toggle;
        PreviewKeyDown += (_, e) => {
            if (Pages.IsVisible && System.Windows.Input.Keyboard.FocusedElement is not (System.Windows.Controls.TextBox or System.Windows.Controls.ComboBox) &&
                e.Key is System.Windows.Input.Key.Left or System.Windows.Input.Key.Right) {
                OpenPage(page + (e.Key == System.Windows.Input.Key.Left ? -1 : 1)); e.Handled=true;
            }
        };
        seconds.Tick += (_, _) => DisplayElapsed();
        if (state.Device is { Envelope: not null } d) profile = Panel.Verify(d, d.Envelope);
        InstalledVersion.Text = $"VakaVPN · Версия {typeof(MainWindow).Assembly.GetName().Version!.ToString(3)}";
        using (var resource = System.Windows.Application.GetResourceStream(new Uri("/VakaVPN;component/brand.ico", UriKind.Relative)).Stream)
        using (var icon = new System.Drawing.Icon(resource, 32, 32)) tray.Icon = (System.Drawing.Icon)icon.Clone();
        tray.DoubleClick += (_, _) => RestoreFromTray();
        StateChanged += (_, _) => { if (WindowState == WindowState.Minimized) { tray.Visible = true; Hide(); } };
        Closed += (_, _) => { timer.Stop(); seconds.Stop(); tray.Dispose(); };
        Auto.IsChecked = state.AutoInstall;
        Loaded += async (_, _) => { timer.Start(); await Task.WhenAll(Refresh(),CheckUpdates(false)); };
        Activated += (_, _) => { if (IsLoaded && !busy) nextCheck = DateTime.MinValue; };
        timer.Tick += async (_, _) => {
            if (resetting) return;
            FeedbackTick();
            if (DateTime.UtcNow >= nextUpdate) await CheckUpdates(false);
            if (state.AutoInstall && available != null && !busy && !installingUpdate && DateTime.UtcNow >= retryAutoInstall)
                await ApplyUpdate();
            if (DateTime.UtcNow >= nextCheck) await Refresh(); else if (!busy) Draw();
        };
        Draw();
    }

    internal void RestoreFromTray()
    {
        Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        var dialog = OwnedWindows.OfType<Window>().LastOrDefault(w => w.IsVisible);
        (dialog ?? this).Activate();
    }

    private static Visibility Visible(bool show) => show ? Visibility.Visible : Visibility.Collapsed;
    private void Save(Saved next) { Vault.Save(next); state = next; }
    private bool entryApplyPaused, refreshingCatalog;
    private string? targetPreset;
    private Guid? switchOperation, sentOperation;
    private long switchSequence;
    private bool undoing;
    private Preset? targetRoute;
    private long? awaitingPresetConnection;
    private bool catalogOnly;
    private Profile? renderedCatalog;
    private Preset? chosenPreset;
    private string renderedQuery = "";
    private sealed record PresetItem(Preset Preset, string Title, string Path, bool Enabled);

    private void DrawCatalog()
    {
        CatalogCard.Visibility = Visible(profile != null && page==2);
        CancelPreset.Visibility = Visible(switchOperation.HasValue);
        CancelPreset.IsEnabled = !undoing;
        CatalogRefresh.IsEnabled = !refreshingCatalog && targetPreset == null;
        PresetOptions.IsEnabled = !changingTunnel && !refreshingCatalog;
        ConfirmPreset.IsEnabled = PresetOptions.IsEnabled && chosenPreset != null && profile?.CanSwitch == true;
        string query = PresetSearch.Text.Trim();
        if (ReferenceEquals(profile, renderedCatalog) && query == renderedQuery) return;
        if (profile?.Connection != renderedCatalog?.Connection && renderedCatalog != null) chosenPreset = null;
        renderedCatalog = profile;
        renderedQuery = query;
        var options = (profile?.Presets ?? []).Where(p => Amnezia.Versions.Contains(p.Protocol)).ToArray();
        var rows = options.Where(p => (p.Name + " " + string.Join(" → ", p.Route ?? []))
            .Contains(query, StringComparison.OrdinalIgnoreCase)).ToArray();
        if (chosenPreset != null) chosenPreset = rows.FirstOrDefault(p => p.Id == chosenPreset.Id && (!p.Active || switchOperation.HasValue));
        PresetOptions.ItemsSource = rows.Select(p => new PresetItem(p, p.Active ? "✓ " + p.Name : p.Name,
            string.Join(" → ", p.Route ?? []), profile?.CanSwitch == true && (!p.Active || switchOperation.HasValue))).ToArray();
        ConfirmPreset.IsEnabled = PresetOptions.IsEnabled && chosenPreset != null && profile?.CanSwitch == true;
        ConfirmPreset.Content = chosenPreset == null ? "Переключиться" : "Переключиться на «" + chosenPreset.Name + "»";
        CatalogInfo.Text = options.Length == 0 ? "Панель пока не опубликовала маршруты для этого устройства."
            : rows.Length == 0 ? "Маршруты не найдены." : profile?.CanSwitch == true ? "" : "Смену маршрута выполняет администратор.";
        CatalogInfo.Visibility = Visible(CatalogInfo.Text.Length > 0);
    }

    private void SearchPresets(object sender, System.Windows.Controls.TextChangedEventArgs args) => DrawCatalog();

    private void ChoosePreset(object sender, RoutedEventArgs args)
    {
        if (sender is not System.Windows.Controls.Button { Tag: Preset selected } || (selected.Active && !switchOperation.HasValue)) return;
        chosenPreset = selected;
        ConfirmPreset.Content = "Переключиться на «" + selected.Name + "»";
        ConfirmPreset.IsEnabled = PresetOptions.IsEnabled && profile?.CanSwitch == true;
    }

    private async void ToggleCatalog(object sender, RoutedEventArgs args)
    {
        bool open = CatalogBody.Visibility != Visibility.Visible;
        CatalogBody.Visibility = Visible(open);
        CatalogToggle.Content = open ? "Маршруты ▴" : "Маршруты ▾";
        if (open) await ManualCatalog();
        else {
            chosenPreset = null; PresetSearch.Clear();
            ConfirmPreset.Content = "Переключиться"; ConfirmPreset.IsEnabled = false;
        }
    }

    private async void RefreshCatalog(object sender, RoutedEventArgs args) => await ManualCatalog();

    private async Task ManualCatalog()
    {
        if (refreshingCatalog || targetPreset != null) return;
        refreshingCatalog = true;
        CatalogStatus.Text = "Обновляем маршруты…";
        DrawCatalog();
        try {
            await Run(async () => {
                await Refresh(CancellationToken.None);
                CatalogStatus.Text = health != "up" ? "Не удалось связаться с панелью."
                    : catalogOnly ? "Маршруты обновлены. Новый профиль VPN пока недоступен."
                    : profile?.Presets == null ? "Каталог маршрутов недоступен." : "Маршруты обновлены.";
            }, wait: true);
        } finally {
            if (CatalogStatus.Text == "Обновляем маршруты…") CatalogStatus.Text = "Не удалось получить маршруты.";
            refreshingCatalog = false; DrawCatalog();
        }
    }

    private async void SelectPreset(object sender, RoutedEventArgs args)
    {
        if (chosenPreset is {} selected && ConfirmPreset.IsEnabled) await RequestRoute(selected);
    }

    private async void UndoPreset(object sender, RoutedEventArgs args)
    {
        if (switchOperation.HasValue && !undoing) await RequestRoute(null);
    }

    internal async Task RequestRoute(Preset? selected)
    {
        if (state.Device is not {} device || profile is not { CanSwitch: true } current) return;
        polling?.Cancel();
        var operationId = switchOperation ??= Guid.NewGuid();
        long sequence = ++switchSequence;
        awaitingPresetConnection = null;
        undoing = selected == null;
        targetPreset = selected?.Name ?? "Прежний маршрут";
        targetRoute = selected;
        chosenPreset = null;
        renderedCatalog = null;
        CatalogStatus.Text = undoing ? "Возвращаем прежний маршрут…" : $"Переключаем на «{targetPreset}»…";
        Draw();
        await Run(async () => {
            if (sequence != switchSequence) return;
            try {
                if (state.Device?.Challenge != device.Challenge || profile?.Connection != current.Connection)
                    throw new InvalidDataException("Подключение изменилось. Обновите список.");
                long id = current.Connection;
                Envelope? confirmed = null;
                if (selected != null || sentOperation == operationId) {
                    sentOperation = operationId;
                    (id, confirmed) = await Panel.SwitchPreset(device, current, selected, operationId, CancellationToken.None);
                }
                if (sequence != switchSequence) return;
                awaitingPresetConnection = id;
                CatalogStatus.Text = $"Ожидаем профиль для «{targetPreset}»…";
                await SyncDevice(device, CancellationToken.None, confirmed);
            } catch (Exception) when (sequence != switchSequence) { }
        }, wait: true);
        if (sequence != switchSequence) return;
        if (awaitingPresetConnection == null && switchOperation != null) {
            targetPreset = null; targetRoute = null; undoing = false;
            CatalogStatus.Text = string.IsNullOrEmpty(Message.Text) ? "Переключение не подтверждено." : Message.Text;
        }
        nextCheck = DateTime.MinValue;
        Draw();
    }

    private async void RetryEntry(object sender, RoutedEventArgs args) { entryApplyPaused = false; await Refresh(); }
    private void DismissEntry(object sender, RoutedEventArgs args) {
        Save(state with { EntryNotice = null });
        Draw();
    }

    private int page;
    private void OpenPage(int value) {
        page=Math.Clamp(value,0,2);choosingConnection=false;
        Settings.Visibility=Visibility.Collapsed;
        CatalogBody.Visibility=Visible(page==2); Draw();
    }
    private void PreviousPage(object s, RoutedEventArgs e)=>OpenPage(page-1);
    private void NextPage(object s, RoutedEventArgs e)=>OpenPage(page+1);
    private void GoPage(object s,RoutedEventArgs e)=>OpenPage(int.Parse((string)((System.Windows.Controls.Button)s).Tag));

    private void Draw()
    {
        EntryBanner.Visibility = Visible(state.Device != null && (state.EntryNotice != null || state.ApplyEntry));
        RetryEntryButton.Visibility = Visible(state.ApplyEntry && entryApplyPaused);
        EntryMessage.Text = state.EntryNotice ?? "Требуется применить новый маршрут.";
        EntryTitle.Text = state.EntryNotice == null ? "Маршрут обновлён" : "Адрес входа обновлён";
        if (state.Device == null) {
            workspace = null; choosingConnection = false;
            if (switchOperation != null) switchSequence++;
            switchOperation = null; undoing = false;
            awaitingPresetConnection = null; targetPreset = null; targetRoute = null; CatalogStatus.Text = "";
            CatalogBody.Visibility = Visibility.Collapsed; CatalogToggle.Content = "Маршруты ▾";
        }
        bool warning = health is "down" or "trust";
        if (!warning) Warning.IsExpanded = false;
        Warning.Visibility = Visible(warning);
        WarningTitle.Text = health == "trust" ? "Проверьте адрес кабинета" : "Панель управления недоступна";
        WarningBody.Text = health == "trust" ? "Ключ кабинета изменился. Свяжитесь с администратором перед новой привязкой." : Advice;
        Setup.Visibility = Visible(!warning && state.Device == null);
        bool choosing = !warning && workspace != null && (page==1 || choosingConnection || profile == null);
        DrawWorkspace(choosing);
        Pending.Visibility = Visible(!warning && !choosing && state.Device != null && profile == null);
        PairCode.Text = state.Device?.Challenge[..8].ToUpperInvariant() ?? "";
        PairDevice.Text = state.Device?.Name ?? "";
        var status = Amnezia.Status();
        bool active = Amnezia.IsActive(status);
        bool settingsOpen=Settings.Visibility==Visibility.Visible;
        if(settingsOpen) {Setup.Visibility=Pending.Visibility=WorkspaceCard.Visibility=Visibility.Collapsed;}
        Pages.Visibility=Visible(profile!=null && !settingsOpen);
        HomeDot.Content=page==0?"●":"○";ConnectionsDot.Content=page==1?"●":"○";RoutesDot.Content=page==2?"●":"○";
        ManageConnections.Visibility=Visibility.Collapsed;
        Connection.Visibility = Visible(!settingsOpen && !choosing && (profile != null || active));
        Hero.Visibility=RouteDetails.Visibility=HomeRefresh.Visibility=Visible(page==0);
        if(page!=0)EntryAddress.Visibility=Visibility.Collapsed;
        Device.Text = profile?.Device ?? "Подключение Windows";
        bool engine = Amnezia.EngineInstalled;
        bool on = status == ServiceControllerStatus.Running && tunnelVerified && !changingTunnel;
        bool transition = changingTunnel || (targetOn && !tunnelVerified) || status is ServiceControllerStatus.StartPending or ServiceControllerStatus.StopPending;
        Orbit.Update(transition || targetPreset != null, on);
        ConnectionStatus.Text = transition ? (active ? "Переключение VPN" : "Подключение VPN")
            : on ? "VPN подключён" : "VPN выключен";
        if (!on) { sessionTime.Reset(); seconds.Stop(); }
        else if (!sessionTime.IsRunning) { sessionTime.Start(); seconds.Start(); }
        Duration.Text = on ? "Туннель активен" : transition ? "Ожидаем службу туннеля"
            : active ? $"Состояние службы · {status}" : "Готов к подключению";
        DisplayElapsed();
        Route.Text = profile?.Route is { Length: > 0 } route ? string.Join(" → ", route) : "По профилю кабинета";
        if (targetPreset != null) {
            Route.Text = targetRoute?.Route is { Length: > 0 } hops ? string.Join(" → ", hops) : targetPreset;
            ConnectionStatus.Text = "Смена маршрута"; Duration.Text = "Переключаем на «" + targetPreset + "»…";
        }
        DrawCatalog();
        if (targetPreset == null && !engine && profile != null && !active) Duration.Text = "Первое подключение потребует разрешения Windows.";
        Orbit.Action.Content = switchOperation.HasValue ? "Отменить" : active || targetOn ? "Отключить VPN" : "Подключить VPN";
        Orbit.Action.IsEnabled = switchOperation.HasValue ? !undoing : !changingTunnel && (active || profile != null);
        ResetBinding.Visibility = Visible(state.Device != null);
        var entries = profile?.Relays ?? [];
        Entries.Visibility = Visible(page==2 && entries.Length > 0);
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
        nextCheck = DateTime.UtcNow.AddSeconds(state.Device is { Envelope: null } ? 5 : IsVisible ? 15 : 60);
        if (DateTime.UtcNow >= nextChannel) {
            nextChannel = DateTime.UtcNow.AddMinutes(5);
            try { if (await Panel.ChannelUpdate(state.Channel.Revision, token) is {} channel) Save(state with { Channel = channel }); }
            catch (Exception e) when (e is HttpRequestException or TaskCanceledException or JsonException or InvalidDataException) { }
        }
        token.ThrowIfCancellationRequested();
        var d = state.Device;
        try {
            await Panel.Check(state.Address, d?.SigningKey, token);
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
        workspace = await Panel.GetWorkspace(d, token);
        ObserveRelease(workspace?.ClientRelease);
        if (workspace != null && workspace.Selected == null) return;
        if (workspace == null && d.Envelope == null && DateTimeOffset.UtcNow.ToUnixTimeSeconds() - d.Created >= 600) {
            Save(state with { Device = null, EntryNotice = null, ApplyEntry = false }); Message.Text = "Срок привязки истёк. Откройте кабинет ещё раз."; return;
        }
        await SyncDevice(d, token);
    }

    private async Task SyncDevice(Identity d, CancellationToken token, Envelope? confirmed = null) {
        Identity? updated;
        try {
            updated = confirmed == null ? await Panel.Sync(d, token) : Panel.AcceptProfile(d, profile, confirmed);
            catalogOnly = false;
        } catch (CatalogOnly metadata) when (profile != null) {
            token.ThrowIfCancellationRequested();
            catalogOnly = true;
            profile = profile with { Presets = metadata.Value.Presets, CanSwitch = metadata.Value.CanSwitch, TrafficPresets=metadata.Value.TrafficPresets??profile.TrafficPresets, PersonalTemplates=metadata.Value.PersonalTemplates??profile.PersonalTemplates, ClientRelease=metadata.Value.ClientRelease };
            ObserveRelease(profile.ClientRelease);
            return;
        }
        token.ThrowIfCancellationRequested();
        if (updated != d) {
            if (updated?.Envelope == null && Amnezia.Status() != null)
                await Task.Run(() => Amnezia.Request("--forget"));
            var previous = profile;
            profile = updated?.Envelope is {} env ? Panel.Verify(updated!, env) : null;
            ObserveRelease(profile?.ClientRelease);
            bool changed = previous != null && !string.IsNullOrEmpty(profile?.EntryRevision)
                && previous.EntryRevision != profile.EntryRevision;
            Save(state with { Device = updated, EntryNotice = updated == null ? null : changed ? profile!.EntryMessage : state.EntryNotice,
                ApplyEntry = updated?.Envelope != null && (state.ApplyEntry || (changed || previous != null && previous.Config != profile?.Config) && Amnezia.IsActive(Amnezia.Status())) });
            if (updated?.Envelope == null) Message.Text = updated == null ? "Кабинет подтвердил отзыв доступа." : "Подключение отозвано. Выберите другое подключение.";
        }
        bool selected = awaitingPresetConnection != null && awaitingPresetConnection == profile?.Connection &&
            updated?.Envelope != null && !catalogOnly && (undoing ||
                (targetRoute != null && profile!.Presets?.Any(p => p.Active && p.Id == targetRoute.Id) == true));
        bool start = selected && !undoing;
        long sequence = switchSequence;
        if (start || state.ApplyEntry && !entryApplyPaused) {
            entryApplyPaused = true;
            if (start) TunnelIntent(true);
            try {
                var next = profile!;
                await Task.Run(() => ApplyConfirmedRoute(next, start));
                Save(state with { ApplyEntry = false });
                entryApplyPaused = false;
            } catch {
                if (start && sequence == switchSequence) {
                    awaitingPresetConnection = null;
                    switchOperation = null;
                    targetRoute = null; targetPreset = null;
                    TunnelIntent(Amnezia.IsActive(Amnezia.Status()));
                    CatalogStatus.Text = "Маршрут сохранён. Не удалось включить VPN.";
                }
                throw;
            }
        }
        if (selected && sequence == switchSequence && !state.ApplyEntry) {
            CatalogStatus.Text = undoing ? "Прежний маршрут восстановлен." : "Выбран маршрут «" + targetPreset + "».";
            switchOperation = null; undoing = false; renderedCatalog = null;
            awaitingPresetConnection = null; targetPreset = null; targetRoute = null;
        }
    }

    internal static void ApplyConfirmedRoute(Profile next, bool start)
    {
        if (start || Amnezia.IsActive(Amnezia.Status()))
            Amnezia.Request("--connect", Amnezia.PreparedEntryIndex(next) ?? 0);
    }

    private void DrawWorkspace(bool open)
    {
        WorkspaceCard.Visibility = Visible(open);
        ManageConnections.Visibility = Visible(workspace != null && profile != null && !open);
        if (!open || workspace is not {} view) { workspaceVersion = null; return; }
        WorkspaceCard.IsEnabled = !busy;
        var snapshot = JsonSerializer.Serialize(view);
        if (workspaceVersion == snapshot) return;
        workspaceVersion = snapshot;
        WorkspaceTitle.Text = view.Device == null ? "Выберите устройство" : $"Подключения · {view.Name}";
        WorkspaceOptions.Children.Clear();
        void Option(string caption, string action, object data, bool enabled) {
            var button = new System.Windows.Controls.Button { Content = caption, IsEnabled = enabled };
            button.Click += async (_, _) => await ChangeWorkspace(action, data);
            WorkspaceOptions.Children.Add(button);
        }
        foreach (var device in view.Devices ?? []) Option(device.Name, "device", new { device = device.Id }, true);
        foreach (var c in view.Connections ?? []) Option(c.Name, "connection", new { connection = c.Id },
            c.Status == "Active" && Amnezia.Versions.Contains(c.Protocol));
        if (WorkspaceOptions.Children.Count == 0) WorkspaceOptions.Children.Add(new System.Windows.Controls.TextBlock {
            Text = view.Device == null ? "Пока нет устройств" : "Пока нет подключений" });
        CreateDevice.Visibility = Visible(view.CanCreateDevice);
        CreateProfile.Visibility = Visible(view.CanCreateConnection && view.Routes?.Length > 0);
        AvailableRoutes.ItemsSource = view.Routes; AvailableRoutes.SelectedIndex = 0;
        LeaveWorkspace.Visibility = Visible(profile != null);
    }

    private async Task ChangeWorkspace(string path, object values)
    {
        await Run(async () => {
            if (state.Device is not {} device) return;
            if (path == "connection" && Amnezia.IsActive(Amnezia.Status()))
                throw new InvalidDataException("Отключите VPN перед выбором другого подключения");
            await Panel.WorkspaceAction(device, path, values);
            workspace = await Panel.GetWorkspace(device, CancellationToken.None);
            if (path == "connection") {
                await SyncDevice(device, CancellationToken.None);
                page=0;choosingConnection = false;
            }
        });
    }
    private async void AddDevice(object sender, RoutedEventArgs args) => await ChangeWorkspace("device", new { });
    private async void AddConnection(object sender, RoutedEventArgs args) {
        if (AvailableRoutes.SelectedItem is Panel.RouteItem route)
            await ChangeWorkspace("connections", new { request = Guid.NewGuid(), preset = route.Id });
    }
    private async void ShowWorkspace(object sender, RoutedEventArgs args) { choosingConnection = true; Draw(); await Refresh(); }
    private void HideWorkspace(object sender, RoutedEventArgs args) { OpenPage(0); }

    private static void Browse(Uri link) => Process.Start(new ProcessStartInfo(link.AbsoluteUri) { UseShellExecute = true });
    private async void Pair(object s, RoutedEventArgs e) => await Run(() => {
        if (state.Device != null) return Task.CompletedTask;
        var d = Panel.NewDevice("VakaVPN", state.Address);
        Save(state with { Device = d }); Browse(Panel.Pairing(d)); nextCheck = DateTime.MinValue; return Task.CompletedTask;
    }, wait: true);
    private void Reopen(object s, RoutedEventArgs e) { if (state.Device != null) Browse(Panel.Pairing(state.Device)); }
    private async void Retry(object s, RoutedEventArgs e) => await Refresh();
    private async void OpenTraffic(object s,RoutedEventArgs args){
        string binding=state.Device?.Challenge??"local";
        var dialog=new TrafficDialog(this,state.Traffic??new TrafficPolicy(),profile?.TrafficPresets??[],
            profile?.PersonalTemplates??[],state.LocalTemplates?.GetValueOrDefault(binding)??[],state.Device,items=>{
                var stored=new Dictionary<string,TrafficPolicy[]>(state.LocalTemplates??new());
                stored[binding]=items; Save(state with{LocalTemplates=stored});
            });
        if(dialog.ShowDialog()!=true)return;
        await Run(async()=>{
            int index=profile==null?0:Amnezia.PreparedEntryIndex(profile)??0;
            bool active=Amnezia.IsActive(Amnezia.Status());
            var old=state.Traffic;Vault.Save(state=state with{Traffic=dialog.Result});
            try{if(active)await Task.Run(()=>Amnezia.Request("--connect",index));}
            catch{Vault.Save(state=state with{Traffic=old});throw;}
        },true);
    }
    private void OpenSettings(object s, RoutedEventArgs e) {
        Settings.Visibility = Visible(Settings.Visibility != Visibility.Visible); Address.Text = state.Address;
        Draw(); if (Settings.Visibility == Visibility.Visible) Address.Focus();
    }
    private async void SetAddress(string? custom)
    {
        await Run(async () => {
            var url = custom == null ? state.Channel.Origin : Panel.Origin(custom);
            await Panel.Check(url, state.Device?.SigningKey);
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

    private string? hintedTag;
    private DateTime hintRetry;
    private void ObserveRelease(string? tag)
    {
        if (tag == null || !Updates.IsNewer(tag, typeof(MainWindow).Assembly.GetName().Version!)) return;
        bool coolingDown=hintedTag == tag && DateTime.UtcNow < hintRetry;
        hintedTag=tag;
        InstallUpdateButton.Content="Обновить VakaVPN до "+tag;
        InstallUpdateButton.Visibility=Visibility.Visible;
        if(checkingUpdate || installingUpdate || available?.Asset.Version==tag[1..] || coolingDown)return;
        hintRetry = DateTime.UtcNow.AddMinutes(2);
        _ = CheckUpdates(false);
    }

    private async Task CheckUpdates(bool manual)
    {
        if (checkingUpdate || installingUpdate) return;
        checkingUpdate = true; nextUpdate = DateTime.UtcNow.AddHours(4);
        try {
            if (manual) UpdateNote.Text = "Проверяем GitHub…";
            VakaVPN.Updates.Cleanup();
            available = await VakaVPN.Updates.Latest();
            InstallUpdateButton.Visibility = Visible(available != null || hintedTag != null);
            UpdateNote.Text = available != null ? "Обновление готово к загрузке." : hintedTag!=null ? "Панель сообщает о версии "+hintedTag : "Установлена последняя версия.";
            if (available != null) {
                InstallUpdateButton.Content = "Установить VakaVPN " + available.Asset.Version;
                if (!manual && state.AutoInstall && !busy) await ApplyUpdate();
            }
        } catch { if (manual) UpdateNote.Text = "Не удалось получить подтверждённое обновление с GitHub."; }
        finally { checkingUpdate = false; }
    }

    private async void InstallUpdate(object s, RoutedEventArgs e) {
        if (available==null) await CheckUpdates(true);
        if(available!=null && !installingUpdate) await ApplyUpdate();
        else if(available==null) Message.Text="Не удалось получить подписанное обновление. Попробуйте ещё раз.";
    }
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
                Settings.Visibility = Visibility.Collapsed;
                health = "checking";
                nextCheck = DateTime.MinValue;
                Message.Text = "Привязка сброшена. Войдите в кабинет для нового кода.";
            }, wait: true);
            if (Setup.IsVisible) SignIn.Focus();
        } finally { resetting = false; }
    }
    private void OpenJournal(object sender, RoutedEventArgs args)
    {
        var dialog = new Window { Owner=this, Title="Журнал клиента", Width=390, Height=490,
            MinWidth=280, WindowStartupLocation=WindowStartupLocation.CenterOwner,
            Background=Background, Foreground=Foreground };
        dialog.SourceInitialized += (_,_)=>WindowFrame.Apply(dialog);
        var body = new System.Windows.Controls.DockPanel { Margin=new Thickness(16) };
        var export = new System.Windows.Controls.Button { Content="Экспортировать журнал", Margin=new Thickness(0,0,0,10) };
        export.Click += (_,_)=>{
            var save = new Microsoft.Win32.SaveFileDialog { FileName="VakaVPN-log.txt", Filter="Текст (*.txt)|*.txt" };
            if (save.ShowDialog(dialog) == true) {
                try { File.WriteAllText(save.FileName,ClientJournal.Read()); }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { export.Content="Не удалось сохранить. Повторить"; }
            }
        };
        System.Windows.Controls.DockPanel.SetDock(export,System.Windows.Controls.Dock.Top); body.Children.Add(export);
        string log=ClientJournal.Read();
        var search=new System.Windows.Controls.TextBox{ToolTip="Поиск по API, IP или событию"};
        var label=new System.Windows.Controls.TextBlock{Text="Поиск по API, IP или событию"};
        System.Windows.Controls.DockPanel.SetDock(label,System.Windows.Controls.Dock.Top);body.Children.Add(label);
        System.Windows.Controls.DockPanel.SetDock(search,System.Windows.Controls.Dock.Top);body.Children.Add(search);
        string category="Все";
        var filters=new System.Windows.Controls.WrapPanel();
        System.Windows.Controls.DockPanel.SetDock(filters,System.Windows.Controls.Dock.Top);body.Children.Add(filters);
        var rows=new System.Windows.Controls.ListBox{Background=Background,Foreground=Foreground};
        void Filter(){
            rows.ItemsSource=log.Split('\n',StringSplitOptions.RemoveEmptyEntries).Reverse().Where(x=>{
                bool api=x.Contains("  API · ");
                bool error=System.Text.RegularExpressions.Regex.IsMatch(x,"ошиб|не удалось|недоступ|HTTP [45][0-9]{2}",System.Text.RegularExpressions.RegexOptions.IgnoreCase);
                return x.Contains(search.Text,StringComparison.OrdinalIgnoreCase) && (category switch{"API"=>api,"VPN"=>!api,"Ошибки"=>error,_=>true});
            }).ToArray();
        }
        foreach(string value in new[]{"Все","VPN","API","Ошибки"}){
            var chip=new System.Windows.Controls.Button{Content=value};
            chip.Click+=(_,_)=>{category=value;foreach(System.Windows.Controls.Button other in filters.Children)other.FontWeight=Equals(other.Content,value)?FontWeights.Bold:FontWeights.Normal;Filter();};
            filters.Children.Add(chip);
        }
        rows.SelectionChanged+=(_,_)=>{
            if(rows.SelectedItem is not string line)return;
            var details=new Window{Owner=dialog,Title="Событие журнала",Width=330,SizeToContent=SizeToContent.Height,WindowStartupLocation=WindowStartupLocation.CenterOwner,Background=Background};
            var content=new System.Windows.Controls.StackPanel{Margin=new Thickness(18)};
            content.Children.Add(new System.Windows.Controls.TextBox{Text=line.Replace(" · ","\n"),IsReadOnly=true,TextWrapping=TextWrapping.Wrap});
            var close=new System.Windows.Controls.Button{Content="Закрыть",IsCancel=true};content.Children.Add(close);
            details.Content=content;details.SourceInitialized+=(_,_)=>WindowFrame.Apply(details);
            details.ShowDialog();rows.SelectedIndex=-1;
        };
        search.TextChanged+=(_,_)=>Filter();Filter();body.Children.Add(rows);
        dialog.Content=body; dialog.ShowDialog();
    }

    private static string EntryHost(string config) =>
        System.Text.RegularExpressions.Regex.Match(config, @"(?im)^\s*Endpoint\s*=\s*(\[[^\]]+\]|[a-zA-Z0-9.:-]+):[0-9]+\s*$").Groups[1].Value.Trim('[',']');

    private void ShowRoute(object sender, RoutedEventArgs args)
    {
        if (profile == null) return;
        int index=Amnezia.PreparedEntryIndex(profile) ?? 0;
        string config=Amnezia.ForEntry(profile.Config, index==0?null:profile.Relays[index-1]);
        var host=EntryHost(config);
        EntryAddress.Text=host.Length>0?"Адрес входа · "+host:"Адрес входа неизвестен";
        EntryAddress.Visibility = EntryAddress.IsVisible?Visibility.Collapsed:Visibility.Visible;
    }

    private void DisplayElapsed()
    {
        if (sessionTime.IsRunning) Duration.Text = sessionTime.Elapsed.ToString(@"hh\:mm\:ss");
    }

    private async void Toggle(object s, RoutedEventArgs e)
    {
        if(switchOperation.HasValue){if(!undoing)UndoPreset(s,e);return;}
        if (changingTunnel) return;
        polling?.Cancel();
        changingTunnel = true;
        Orbit.Update(true, false);
        int selectedIndex=Math.Max(0,Entries.SelectedIndex);
        string endpoint=profile==null?"":EntryHost(Amnezia.ForEntry(profile.Config, selectedIndex>0 && selectedIndex<=profile.Relays.Length?profile.Relays[selectedIndex-1]:null));
        ClientJournal.Record("VPN · Запрошено переключение"+(endpoint.Length>0?" · Вход "+endpoint:""));
        await Dispatcher.Yield(DispatcherPriority.Render);
        bool up = targetOn || Amnezia.IsActive(Amnezia.Status());
        TunnelIntent(!up);
        int index = Math.Max(0, Entries.SelectedIndex);
        Draw();
        try {
            await Run(async () => {
                if (Amnezia.IsActive(Amnezia.Status()) != up) return;
                try { await Task.Run(() => Amnezia.Request(up ? "--disconnect" : "--connect", index)); }
                catch { if (!up && Amnezia.PreparedEntryIndex(profile!) == null) TunnelIntent(false); throw; }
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
