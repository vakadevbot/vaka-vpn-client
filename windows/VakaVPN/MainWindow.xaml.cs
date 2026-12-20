using W = System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Animation;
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
    private string? selectionBinding;
    private bool selectionAccepted, loadingSelection;
    private object? retrySelection;
    internal Func<Identity, string, object, Task> WriteSelection = Panel.WorkspaceAction;
    private Panel.ConnectionItem? connectionChoice;
    private bool keepSelectedTunnel, previousRunning;
    private long previousConnection;
    private CancellationTokenSource? selectionCancellation;
    internal Func<Identity, CancellationToken, Task<Panel.Workspace?>> ReadDevice = Panel.GetWorkspace;
    private readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromSeconds(5) };
    private readonly Forms.NotifyIcon tray = new() { Text = "VakaVPN" };
    private readonly SemaphoreSlim operation = new(1, 1);
    private CancellationTokenSource? polling;
    private bool busy, resetting, changingTunnel;
    private long? probingConnection;
    private readonly DispatcherTimer seconds = new() { Interval = TimeSpan.FromSeconds(1) };
    private string health = "checking";
    private DateTime nextCheck, nextChannel, nextUpdate, retryAutoInstall;
    private Release? available;
    private bool checkingUpdate, installingUpdate, stopping;
    private long lastWheel;
    private const string Advice = "Если Вы не знаете новый адрес, пожалуйста, ничего не трогайте. Свяжитесь с администратором или дождитесь обновления";

    public MainWindow(bool background = false, bool afterUpdate = false)
    {
        InitializeComponent();
        SourceInitialized += (_, _) => {
            WindowFrame.Apply(this);
            WindowActivation.Listen(this);
        };
        Orbit.Action.Click += Toggle;
        PreviewMouseWheel += (_,e)=>{
            if (!Pages.IsVisible || e.Delta==0 || KeyboardInput(e.OriginalSource as DependencyObject)) return;
            // Keep nested route lists and a vertically overflowing page in control of the wheel even at either edge.
            for(var item=e.OriginalSource as DependencyObject;item!=null;item=ParentOf(item)){
                if(item is W.ScrollViewer scroll && scroll.VerticalScrollBarVisibility!=W.ScrollBarVisibility.Disabled && scroll.ScrollableHeight>0) return;
            }
            e.Handled=true;
            long now=Environment.TickCount64;
            if(now-lastWheel>=280) OpenPage(page+Math.Sign(e.Delta));
            lastWheel=now;
        };
        PreviewKeyDown += (_, e) => {
            if (Pages.IsVisible && System.Windows.Input.Keyboard.FocusedElement is not (System.Windows.Controls.TextBox or System.Windows.Controls.ComboBox) &&
                e.Key is System.Windows.Input.Key.Left or System.Windows.Input.Key.Right) {
                OpenPage(page + (e.Key == System.Windows.Input.Key.Left ? -1 : 1)); e.Handled=true;
            }
        };
        seconds.Tick += (_, _) => DisplayElapsed();
        networkClock.Tick += (_, _) => NetworkTick();
        if (state.Device is { Envelope: not null } d) profile = Panel.Verify(d, d.Envelope);

        if (profile != null && state.OwnsTraffic && state.TrafficSource == null && state.Traffic is {} priorRules)
            state = state with { TrafficSource = Saved.Source(priorRules, profile) };
        if (state.Screens is {} saved && saved.Binding == state.Device?.Challenge && saved.Origin == state.Address) {
            workspace = saved.View;
            RestoreChecks(saved);
        }

        using (var resource = System.Windows.Application.GetResourceStream(new Uri("/VakaVPN;component/brand.ico", UriKind.Relative)).Stream)
        using (var icon = new System.Drawing.Icon(resource, 32, 32)) tray.Icon = (System.Drawing.Icon)icon.Clone();
        ConfigureTray(background);
        RestoreSession();
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged += NetworkChanged;
        Closed += (_, _) => {
            System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged -= NetworkChanged;
            activeProbe?.Cancel(); networkClock.Stop(); timer.Stop(); seconds.Stop(); tray.Dispose();
        };
        Loaded += async (_, _) => {
            if (started) return;
            started = true;
            if (background) Hide();
            await StartSavedTunnel(afterUpdate);
            FeedbackTick();
            networkClock.Start(); timer.Start(); await Task.WhenAll(Refresh(),CheckUpdates(false)); };
        Activated += (_, _) => { enteringServices=true; if (IsLoaded && !busy) nextCheck = DateTime.MinValue; };
        timer.Tick += async (_, _) => {
            if (resetting) return;
            FeedbackTick();
            if (DateTime.UtcNow >= nextUpdate) await CheckUpdates(false);
            else if (available != null && !busy && !installingUpdate && !checkingUpdate && DateTime.UtcNow >= retryAutoInstall)
                await CheckUpdates(false);
            if (DateTime.UtcNow >= nextCheck) await Refresh(); else if (!busy) Draw();
        };
        Draw();
    }

    private static DependencyObject? ParentOf(DependencyObject item) => item is Visual ? VisualTreeHelper.GetParent(item) : LogicalTreeHelper.GetParent(item);
    private static bool KeyboardInput(DependencyObject? item){
        for(;item!=null;item=ParentOf(item)) if(item is W.TextBox or W.ComboBox)return true;
        return false;
    }

    internal void RestoreFromTray()
    {
        Opacity=1; ShowInTaskbar=true; ShowActivated=true;
        Draw();
        Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        var dialog = OwnedWindows.OfType<Window>().LastOrDefault(w => w.IsVisible);
        (dialog ?? this).Activate();
    }

    private static Visibility Visible(bool show) => show ? Visibility.Visible : Visibility.Collapsed;
    private void Remember(Identity device, Panel.Workspace? view) {
        if (device.Challenge != state.Device?.Challenge || device.Origin != state.Address) return;
        workspace = view;
        var old = state.Screens;
        var snapshot = view?.Device == null || view.Connections == null ? null :
            new ScreenCache(device.Challenge, device.Origin, view, DateTimeOffset.UtcNow, old?.Results, old?.Checked, old?.Path);
        SaveScreens(snapshot);
    }

    private void SaveScreens(ScreenCache? snapshot) {
        try { Save(state with { Screens = snapshot }); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or CryptographicException) {
            state = state with { Screens = snapshot };
        }
    }

    private void Save(Saved next) {
        if (state.Device?.Challenge != next.Device?.Challenge || state.Address != next.Address || next.Device == null) {
            next = next with { Screens = null };
            workspace = null;
            ResetServiceChecks(null);
            drawnServices = null;
            lastServicesCheck = null;
        }
        if (state.Device?.Challenge != next.Device?.Challenge ||
            (state.Device?.Envelope != null && next.Device?.Envelope == null))
            next = next.WithTrafficDefault(null);
        Vault.Save(next); state = next;
    }

    private async Task ApplyTrafficDefault(Profile current) {
        if (detail=="traffic" && current.TrafficAccess!="edit") SettingsMenu();
        var next = state.WithTrafficDefault(current);
        if (ReferenceEquals(next, state)) return;
        var previous = state.Traffic;
        var previousCustom = state.CustomTraffic;
        var previousSource = state.TrafficSource;
        Save(next);
        try {
            if (Amnezia.IsActive(Amnezia.Status()) && !state.ApplyEntry)
                await StartServiceIfWanted(() => ApplyConfirmedRoute(current, false));
        } catch {
            Save(state with { Traffic = previous, CustomTraffic = previousCustom, TrafficSource = previousSource });
            throw;
        }
    }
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
    private sealed record PresetItem(Preset Preset, string Title, string Path, bool Enabled, bool Picked)
    {
        public string Surface => Picked ? "#34283F" : "#1B1922";
        public string Outline => Picked ? "#A574CE" : "#35313F";
        public string Mark => Picked ? "✓" : "○";
    }

    private void DrawCatalog()
    {
        CatalogCard.Visibility = Visible(profile != null && catalogOpen);
        CancelPreset.Visibility = Visible(switchOperation.HasValue);
        CancelPreset.IsEnabled = !undoing;
        CatalogRefresh.IsEnabled = !refreshingCatalog && targetPreset == null;
        PresetOptions.IsEnabled = !changingTunnel && !refreshingCatalog;
        ConfirmPreset.IsEnabled = PresetOptions.IsEnabled && (chosenPreset!=null && profile?.CanSwitch==true || chosenPreset==null && profile?.Presets?.Any(p=>p.Active)==true);
        string query = PresetSearch.Text.Trim();
        PresetSearch.Visibility=Visible((profile?.Presets?.Length??0)>5 || query.Length>0);
        CatalogStatus.Visibility=Visible(CatalogStatus.Text.Length>0);
        if (ReferenceEquals(profile, renderedCatalog) && query == renderedQuery) return;
        if (profile?.Connection != renderedCatalog?.Connection && renderedCatalog != null) chosenPreset = null;
        renderedCatalog = profile;
        renderedQuery = query;
        var options = (profile?.Presets ?? []).Where(p => Amnezia.Versions.Contains(p.Protocol)).ToArray();
        var rows = options.Where(p => (p.Name + " " + string.Join(" → ", p.Route ?? []))
            .Contains(query, StringComparison.OrdinalIgnoreCase)).ToArray();
        if (chosenPreset != null) chosenPreset = rows.FirstOrDefault(p => p.Id == chosenPreset.Id && (!p.Active || switchOperation.HasValue));
        PresetOptions.ItemsSource = rows.Select(p => new PresetItem(p, p.Name,
            string.Join(" → ", p.Route ?? []), profile?.CanSwitch == true, chosenPreset == null ? p.Active : chosenPreset.Id == p.Id)).ToArray();
        ConfirmPreset.IsEnabled = PresetOptions.IsEnabled && (chosenPreset!=null && profile?.CanSwitch==true || chosenPreset==null && profile?.Presets?.Any(p=>p.Active)==true);
        ConfirmPreset.Content = chosenPreset==null && options.Any(p=>p.Active) ? "Готово" : "Переключиться";
        CatalogInfo.Text = options.Length == 0 ? "Панель пока не опубликовала маршруты для этого устройства."
            : rows.Length == 0 ? "Маршруты не найдены." : profile?.CanSwitch == true ? "" : "Смену маршрута выполняет администратор.";
        CatalogInfo.Visibility = Visible(CatalogInfo.Text.Length > 0);
    }

    private void SearchPresets(object sender, System.Windows.Controls.TextChangedEventArgs args) => DrawCatalog();

    private void ChoosePreset(object sender, RoutedEventArgs args)
    {
        if (sender is not W.Button {Tag: Preset selected} || profile?.CanSwitch!=true)return;
        chosenPreset=selected.Active && !switchOperation.HasValue ? null : selected;
        renderedCatalog=null;
        DrawCatalog();
    }

    private async void RefreshCatalog(object sender, RoutedEventArgs args) => await RefreshWithUpdates();

    private Task RefreshWithUpdates() => Task.WhenAll(CheckUpdates(true), ManualCatalog());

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
        if (!ConfirmPreset.IsEnabled)return;
        if (chosenPreset is {} selected)await RequestRoute(selected);else OpenPage(0);
    }

    private async void UndoPreset(object sender, RoutedEventArgs args)
    {
        if (switchOperation.HasValue && !undoing) await RequestRoute(null);
    }

    internal async Task RequestRoute(Preset? selected, Dictionary<string,string>? answers = null)
    {
        if (selected?.Parameters is { Length: > 0 } fields && answers == null) {
            ShowDetail("parameters", selected.Name);
            var values = new Dictionary<string,string>();
            var submit = new W.Button { Content = "Переключиться" };
            void Render() {
                DetailContent.Children.Clear();
                submit.IsEnabled = DrawParameters(DetailContent, fields, values, Render);
                DetailContent.Children.Add(submit);
            }
            submit.Click += async (_,_) => await RequestRoute(selected, values);
            Render();
            return;
        }

        if (state.Device is not {} device || profile is not { CanSwitch: true } current) return;
        polling?.Cancel();
        if (selected != null && !stopping) manualOff = false;
        var operationId = switchOperation ??= Guid.NewGuid();
        long sequence = ++switchSequence;
        awaitingPresetConnection = null;
        undoing = selected == null;
        targetPreset = selected?.Name ?? "Прежний маршрут";
        targetRoute = selected;
        chosenPreset = null;
        renderedCatalog = null;
        CatalogStatus.Text = undoing ? "Возвращаем прежний маршрут…" : $"Переключаем на «{targetPreset}»…";
        if(selected!=null) OpenPage(0);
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
                    (id, confirmed) = await Panel.SwitchPreset(device, current, selected, operationId, CancellationToken.None, answers);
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
    private bool catalogOpen;
    private void OpenCatalog(object sender, RoutedEventArgs args) => OpenRouteCatalog();
    internal void OpenRouteCatalog() {
        OpenPage(0);
        catalogOpen=true;
        CatalogBody.Visibility=Visibility.Visible;
        Draw();
    }
    private void OpenPage(int value) {
        if(value==1 && state.GuideStep==1 && workspace?.Device!=null)SetGuide(2);
        if(value==2 && state.GuideStep==7 && profile!=null)SetGuide(8);
        if(value==2) enteringServices=true;
        catalogOpen=false;
        int next=Math.Clamp(value,0,2),direction=Math.Sign(next-page);
        page=next;choosingConnection=false;detail="";
        if(direction!=0){chosenPreset=null;renderedCatalog=null;}

        Settings.Visibility=Visibility.Collapsed;
        CatalogBody.Visibility=Visibility.Collapsed; Draw();
        if(direction!=0){BodyScroll.ScrollToTop();AnimatePage(direction);}
    }
    private void GoHome(object sender,RoutedEventArgs e) { OpenPage(0);BodyScroll.ScrollToTop(); }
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
            CatalogBody.Visibility = Visibility.Collapsed;
        }
        DrawGuide();
        bool warning = health is "down" or "trust";
        if (!warning) Warning.IsExpanded = false;
        Warning.Visibility = Visible(warning);
        WarningTitle.Text = health == "trust" ? "Проверьте адрес кабинета" : "Панель управления недоступна";
        WarningBody.Text = health == "trust" ? "Ключ кабинета изменился. Свяжитесь с администратором перед новой привязкой." : Advice;
        if (warning && page is 1 or 2 && state.Screens is {} cache)
            WarningTitle.Text += $" · список от {cache.Updated.LocalDateTime:dd.MM HH:mm}";
        Setup.Visibility = Visible(!warning && state.Device == null);
        if (selectionBinding != state.Device?.Challenge) { selectionBinding = null; connectionChoice = null; }
        bool choosing = selectionBinding != null && connectionChoice == null || workspace != null && (profile == null || (page==1 || choosingConnection));
        DrawWorkspace(choosing);
        Pending.Visibility = Visible(!warning && !choosing && state.Device != null && profile == null);
        PairCode.Text = state.Device?.Challenge[..8].ToUpperInvariant() ?? "";
        PairDevice.Text = state.Device?.Name ?? "";
        var status = Amnezia.Status();
        bool active = Amnezia.IsActive(status);
        bool settingsOpen=Settings.Visibility==Visibility.Visible;
        if(settingsOpen) {Setup.Visibility=Pending.Visibility=WorkspaceCard.Visibility=Visibility.Collapsed;}
        Pages.Visibility=SideNav.Visibility=Visible(profile!=null && !settingsOpen);
        string gear=settingsOpen?"close":"gear";
        if (!Equals(Gear.Tag,gear)) { Gear.Tag=gear; Gear.Content=NavigationIcon(this,gear,19); }
        Gear.ToolTip=settingsOpen?"Закрыть":"Настройки";
        System.Windows.Automation.AutomationProperties.SetName(Gear,(string)Gear.ToolTip);
        Body.VerticalAlignment=!settingsOpen && page==0 && !catalogOpen && profile!=null?VerticalAlignment.Center:VerticalAlignment.Top;
        if(settingsOpen){EntryBanner.Visibility=Warning.Visibility=Visibility.Collapsed;}

        HomeDot.Content=page==0?"●":"○";ConnectionsDot.Content=page==1?"●":"○";ServicesDot.Content=page==2?"●":"○";
        ManageConnections.Visibility=Visibility.Collapsed;
        Connection.Visibility = Visible(!settingsOpen && !choosing && (profile != null || active));
        Hero.Visibility=RouteDetails.Visibility=HomeRefresh.Visibility=Visible(page==0 && !catalogOpen);
        ServicesPage.Visibility=Visible(page==2 && !settingsOpen);
        if (page==2 && !settingsOpen) DrawServices();

        Device.Text = " · " + (profile?.ConnectionName ?? profile?.Device ?? "Подключение Windows");
        CatalogContext.Text=(profile?.ConnectionName??"") + (profile?.Device==null?"":" · "+profile.Device);

        bool on = status == ServiceControllerStatus.Running && (tunnelVerified || restoringSession) && !changingTunnel;
        bool transition = changingTunnel || (targetOn && !on) || status is ServiceControllerStatus.StartPending or ServiceControllerStatus.StopPending;
        Orbit.Update(transition || targetPreset != null, on,stopping || status==ServiceControllerStatus.StopPending);
        ConnectionStatus.Text = stopping || status==ServiceControllerStatus.StopPending ? "Отключаемся…" : transition ? "Подключаемся…" : on ? "Подключён" : "Отключён";
        if (!active && CurrentUnavailable) ConnectionStatus.Text = "Подключение недоступно";
        if (on) seconds.Start(); else seconds.Stop();
        Duration.Text="";
        DisplayElapsed();
        Route.Text = profile?.Route is { Length: > 0 } route ? string.Join(" → ", route) : "По профилю кабинета";
        if (targetPreset != null) {
            Route.Text = targetRoute?.Route is { Length: > 0 } hops ? string.Join(" → ", hops) : targetPreset;
            ConnectionStatus.Text = "Переключаем на «" + targetPreset + "»…"; Duration.Text="";
        }
        DrawCatalog();

        bool disconnect = CanDisconnect(status);
        Orbit.Action.Content = disconnect ? "Отключить VPN" : switchOperation.HasValue ? "Отменить" : "Подключить VPN";
        Orbit.Action.IsEnabled = disconnect || (connectionChoice == null &&
            (switchOperation.HasValue ? !undoing : profile != null && !CurrentUnavailable));
        DrawImpulse(status,settingsOpen);
        ResetBinding.Visibility = Visible(state.Device != null);
        var entries = profile?.Relays ?? [];
        EntryChooser.Visibility=Visible(settingsOpen && detail=="route" && entries.Length>0);
        EntryChooser.IsEnabled=!busy && !active;
        selectedEntryIndex=Math.Clamp(selectedEntryIndex,0,entries.Length);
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

    private async Task Refresh()
    {
        if (selectionBinding != null) {
            if (selectionAccepted && !loadingSelection) await LoadSelection(null);
            return;
        }
        await Run(async () => {
            using var source = new CancellationTokenSource();
            polling = source;
            try { await Refresh(source.Token); }
            catch (OperationCanceledException) when (source.IsCancellationRequested) { }
            finally { polling = null; }
        });
    }

    private async Task Refresh(CancellationToken token) {
        if (state.Device is { PendingSelection: > 0 } pending && pending.Origin == state.Address) {
            nextCheck = DateTime.UtcNow.AddSeconds(15);
            await SyncDevice(pending, token);
            return;
        }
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
            if (before != "down" && !IsVisible) tray.ShowBalloonTip(5000, "VakaVPN", "Панель управления недоступна", Forms.ToolTipIcon.Warning);
            return;
        }
        if (d == null) return;
        Remember(d, await Panel.GetWorkspace(d, token));
        StartAutomaticProbe(d, workspace);
        ObserveRelease(workspace?.ClientRelease);
        if(workspace?.Decisions is { Length:>0 }) _=ReviewDecisions(d,workspace);
        if (workspace != null && workspace.Selected == null && profile == null) return;
        if (workspace == null && d.Envelope == null && DateTimeOffset.UtcNow.ToUnixTimeSeconds() - d.Created >= 600) {
            Save(state with { Device = null, EntryNotice = null, ApplyEntry = false }); Message.Text = "Срок привязки истёк. Откройте кабинет ещё раз."; return;
        }
        await SyncDevice(d, token);
    }

    private async Task SyncDevice(Identity d, CancellationToken token, Envelope? confirmed = null,long? expectedConnection=null,bool keepVpnOn=false, Identity? cached=null) {
        Identity? updated;
        try {
            updated = cached ?? (confirmed == null ? await Panel.Sync(d, token) : Panel.AcceptProfile(d, profile, confirmed));
            catalogOnly = false;
        } catch(CatalogOnly) when(expectedConnection.HasValue){throw new InvalidDataException("Панель ещё не подтвердила выбранное подключение");
        } catch (CatalogOnly metadata) when (profile != null) {
            token.ThrowIfCancellationRequested();
            catalogOnly = true;
            profile = profile with { TrafficAccess=metadata.Value.TrafficAccess, Presets = metadata.Value.Presets, CanSwitch = metadata.Value.CanSwitch, TrafficPresets=metadata.Value.TrafficPresets??profile.TrafficPresets, DefaultTrafficPreset=metadata.Value.TrafficPresets==null?profile.DefaultTrafficPreset:metadata.Value.DefaultTrafficPreset, PersonalTemplates=metadata.Value.PersonalTemplates??profile.PersonalTemplates, ClientRelease=metadata.Value.ClientRelease };
            ObserveRelease(profile.ClientRelease);
            await ApplyTrafficDefault(profile);
            return;
        }
        token.ThrowIfCancellationRequested();
        if(expectedConnection.HasValue && updated?.Envelope is {} candidate && Panel.Verify(updated,candidate).Connection!=expectedConnection)
            throw new InvalidDataException("Панель ещё не подтвердила выбранное подключение");
        if (expectedConnection.HasValue) {
            CancelSelection.Visibility = Visibility.Collapsed;
            if (inlineCancel != null) inlineCancel.IsEnabled = false;
        }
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
        if (profile != null) await ApplyTrafficDefault(profile);
        bool selected = awaitingPresetConnection != null && awaitingPresetConnection == profile?.Connection &&
            updated?.Envelope != null && !catalogOnly && (undoing ||
                (targetRoute != null && profile!.Presets?.Any(p => p.Active && p.Id == targetRoute.Id) == true));
        bool start = !manualOff && (selected && !undoing || keepVpnOn && expectedConnection.HasValue && profile?.Connection==expectedConnection && updated?.Envelope!=null);
        long sequence = switchSequence;
        if (start || state.ApplyEntry && !entryApplyPaused) {
            entryApplyPaused = true;
            if (start) TunnelIntent(true);
            try {
                var next = profile!;
                if (cached != null) {
                    tunnelVerified = false;
                    Draw();
                }
                await StartServiceIfWanted(() => ApplyConfirmedRoute(next, start));
                Save(state with { ApplyEntry = false });
                entryApplyPaused = false;
            } catch {
                if (!manualOff && start && sequence == switchSequence && selected) {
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

    private W.Button? inlineCancel;
    private long? highlightedConnection;

    private void PendingConnection(W.Button row, bool cancelling, bool canCancel)
    {
        // Replace the clickable wrapper so only the cancel action accepts input.
        var border = (W.Border)row.Content;
        row.Content = null;
        WorkspaceOptions.Children.Remove(row);
        border.Margin = row.Margin;
        WorkspaceOptions.Children.Add(border);
        var dock = (W.DockPanel)border.Child;
        dock.Children.RemoveAt(1);
        var copy = (W.StackPanel)dock.Children[1];
        copy.Children.RemoveRange(1, copy.Children.Count - 1);
        var status = new W.TextBlock {
            Text = cancelling ? "Отменяем…" : "Переключаем…",
            FontSize = 13, Foreground = Brushes.Lavender, Margin = new Thickness(0,3,0,0)
        };
        System.Windows.Automation.AutomationProperties.SetLiveSetting(status,
            System.Windows.Automation.AutomationLiveSetting.Polite);
        copy.Children.Add(status);
        if (canCancel) {
            inlineCancel = new W.Button {
                Content = "Отменить", Style = (Style)FindResource("Quiet"),
                Padding = new Thickness(10,5,10,5), Margin = new Thickness(0), FontSize = 13
            };
            System.Windows.Automation.AutomationProperties.SetName(inlineCancel, "Отменить переключение");
            inlineCancel.Click += CancelConnectionSelection;
            W.DockPanel.SetDock(inlineCancel, W.Dock.Right);
            dock.Children.Insert(1, inlineCancel);
        }
        var fill = Color.FromRgb(73,39,113);
        var light = new GradientStop(Color.FromRgb(147,88,207), .5);
        var brush = new LinearGradientBrush {
            StartPoint = new Point(0,.5), EndPoint = new Point(1,.5),
            GradientStops = { new GradientStop(fill,0), light, new GradientStop(fill,1) }
        };
        border.Background = brush;
        var outline = new SolidColorBrush(Color.FromRgb(196,139,255));
        border.BorderBrush = outline;
        if (state.DisableImpulse || !SystemParameters.ClientAreaAnimation) return;
        var motion = new DoubleAnimation(-.5, 1.5, TimeSpan.FromSeconds(1.85)) {
            RepeatBehavior = RepeatBehavior.Forever
        };
        var left = brush.GradientStops[0];
        var right = brush.GradientStops[2];
        border.Loaded += (_,_) => {
            outline.BeginAnimation(SolidColorBrush.ColorProperty, new ColorAnimation(
                Color.FromRgb(156,91,224), Color.FromRgb(224,182,255), TimeSpan.FromMilliseconds(780)) {
                AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever
            });
            foreach (var stop in brush.GradientStops) {
                double offset = stop == left ? -.5 : stop == right ? .5 : 0;
                var travel = motion.Clone();
                travel.From += offset;
                travel.To += offset;
                stop.BeginAnimation(GradientStop.OffsetProperty, travel);
            }
        };
        border.Unloaded += (_,_) => {
            outline.BeginAnimation(SolidColorBrush.ColorProperty, null);
            foreach (var stop in brush.GradientStops)
                stop.BeginAnimation(GradientStop.OffsetProperty, null);
        };
    }

    private void DrawWorkspace(bool open)
    {
        WorkspaceCard.Visibility = Visible(open);
        ManageConnections.Visibility = Visible(workspace != null && profile != null && !open);
        long? pending = open && loadingSelection && connectionChoice != null &&
            workspace?.Connections?.Any(c => c.Id == connectionChoice.Id) == true ? connectionChoice.Id : null;
        bool cancelling = selectionCancellation?.IsCancellationRequested == true;
        DeviceLoading.Visibility = Visible(selectionBinding != null && pending == null);
        DeviceStatus.Visibility = Visible(connectionChoice == null || !ImpulseCard.IsVisible);
        DeviceSpinner.Visibility = Visible(loadingSelection);
        DeviceSpinner.IsIndeterminate = loadingSelection;
        RetryDevice.Visibility = Visible(selectionAccepted && !loadingSelection);
        CancelSelection.Visibility = Visible(connectionChoice != null && (!loadingSelection || profile?.Connection != connectionChoice.Id) && selectionCancellation is { IsCancellationRequested:false });
        WorkspaceActions.Visibility = Visible(selectionBinding == null || connectionChoice != null);
        if (selectionBinding != null && connectionChoice == null) {
            WorkspaceCard.IsEnabled = true;
            WorkspaceTitle.Text = connectionChoice?.Name ?? "Выбор устройства";
            workspaceVersion = null;
            return;
        }
        if (!open || workspace is not {} view) { workspaceVersion = null; return; }
        WorkspaceCard.IsEnabled = pending.HasValue || (selectionBinding == null && (!busy || polling != null));
        WorkspaceContext.IsEnabled = CreateProfile.IsEnabled = CreateDevice.IsEnabled = !pending.HasValue;
        var snapshot = JsonSerializer.Serialize(view) + $"|{pending}|{cancelling}|{CancelSelection.Visibility}|" + probingConnection + "|" +
            string.Join(",", (view.Connections ?? []).Where(HealthyHere).Select(c => c.Id));
        if (workspaceVersion == snapshot) return;
        workspaceVersion = snapshot;
        inlineCancel = null;
        var lastHighlight = highlightedConnection;
        highlightedConnection = pending;
        WorkspaceTitle.Text = view.Device == null ? "Мои устройства" : "Подключения";
        WorkspaceContext.Content=view.Name+"  ⌄";WorkspaceContext.Visibility=Visible(view.Device!=null);
        WorkspaceOptions.Children.Clear();
        foreach (var device in view.Devices ?? [])
            Row(WorkspaceOptions,device.Name,"","desktop","›",()=>_ = ChooseDevice(new {device=device.Id}, $"Выбираем «{device.Name}»…"));
        foreach(var request in view.Reviews ?? []) {
            if(!request.Visible)continue;
            var rejected=request.Status=="rejected";
            var row=Row(WorkspaceOptions,request.Name,rejected?"Отклонено":request.Status=="issuing"?"Оформляется":"На рассмотрении","link",rejected?"›":"…",
                ()=>new NoticeDialog(this,request.Title,request.Details,false).ShowDialog());
            row.IsEnabled=rejected;
        }
        foreach (var c in view.Connections ?? []) {
            bool selected=(connectionChoice == null ? view.Selected : previousConnection)==c.Id;
            string path = c.Route is { Length: > 0 } ? c.Route.Length>1 ? c.Route[0]+" → "+c.Route[^1] : c.Route[0] : Amnezia.ProtocolName(c.Protocol);
            bool selectable = SelectableHere(c);
            if (selectable && state.Device is {} identity && probeSchedule.Checked(identity.Challenge, c, DateTimeOffset.UtcNow) is {} checkedAt)
                path += $" · Проверено {checkedAt.LocalDateTime:HH:mm}";
            var row = Row(WorkspaceOptions, c.Name, selectable ? path : (c.Status == "Revoked" ? "Доступ отозван · " : "Недоступно · ") + path,
                "link", selected ? "✓" : "○", () => { if (SelectableHere(c)) _ = ChooseConnection(view, c); }, selected && selectable, warning: selectable && !HealthyHere(c));
            if (pending == c.Id) {
                PendingConnection(row, cancelling, CancelSelection.Visibility == Visibility.Visible);
                continue;
            }
            if (!selectable) {
                row.IsEnabled = false;
                row.Opacity = 0.72;
                row.Background = Brushes.DimGray;
                System.Windows.Automation.AutomationProperties.SetHelpText(row, "Недоступно");
            }
            if (pending == null && lastHighlight == c.Id && SystemParameters.ClientAreaAnimation) {
                var surface = (SolidColorBrush)((W.Border)row.Content).Background;
                surface.BeginAnimation(SolidColorBrush.ColorProperty, new ColorAnimation(
                    Color.FromRgb(94,53,143), surface.Color, TimeSpan.FromMilliseconds(280)));
            }
            if (pending.HasValue || lastHighlight.HasValue && lastHighlight != c.Id) {
                double normal = row.Opacity;
                row.Opacity = pending.HasValue ? .37 * normal : normal;
                if (SystemParameters.ClientAreaAnimation && pending != lastHighlight)
                    row.BeginAnimation(OpacityProperty, new DoubleAnimation(
                        pending.HasValue ? normal : .37 * normal, row.Opacity, TimeSpan.FromMilliseconds(280)));
            }
            if (c.ProbeAvailable && c.Status == "Active") {
                var border = (W.Border)row.Content;
                var copy = (W.StackPanel)((W.DockPanel)border.Child).Children[2];
                var probe = new W.Button {
                    Content=probingConnection == c.Id ? "Проверяем подключение…" : "Проверить с этого устройства",
                    FontSize=13, Margin=new Thickness(0,9,0,0), Padding=new Thickness(8),
                    Style=(Style)FindResource("Quiet"), IsEnabled=automaticProbe || !probingConnection.HasValue
                };
                System.Windows.Automation.AutomationProperties.SetName(probe,"Проверить с этого устройства");
                probe.Click+=(_,e)=>{e.Handled=true;_ = ProbeConnection(c);};
                copy.Children.Add(probe);
            }
        }
        if (WorkspaceOptions.Children.Count == 0) WorkspaceOptions.Children.Add(new System.Windows.Controls.TextBlock {
            Text = view.Device == null ? "Пока нет устройств" : "Пока нет подключений" });
        if (view.CanDeleteConnection && view.Connections is { Length: > 0 })
            DestructiveButton(WorkspaceOptions, "Удалить подключение", () => ShowRemoveConnections(view));
        if (pending.HasValue)
            foreach (var button in WorkspaceOptions.Children.OfType<W.Button>())
                button.IsEnabled = false;
        CreateDevice.Visibility = Visible(view.CanCreateDevice);
        CreateProfile.Visibility = Visible(view.CanCreateConnection && view.Routes?.Length > 0);


    }

    private bool CurrentUnavailable => health == "up" && workspace?.Connections?.Any(c => c.Id == profile?.Connection && !SelectableHere(c)) == true;

    private void ShowRemoveConnections(Panel.Workspace view)
    {
        ShowDetail("remove", "Удалить подключение");
        foreach (var connection in view.Connections ?? [])
            Row(DetailContent, connection.Name, string.Join(" → ", connection.Route ?? []), "link", "›",
                () => _ = RemoveConnection(view, connection));
    }

    private async Task RemoveConnection(Panel.Workspace view, Panel.ConnectionItem connection)
    {
        if (state.Device is not {} identity || workspace?.Device != view.Device || workspace?.CanDeleteConnection != true) return;
        if (new BindingDialog(this, $"Удалить «{connection.Name}»?",
            $"Устройство «{view.Name}». Подключение и его ключи будут удалены навсегда. Остальные подключения сохранятся.", "Удалить навсегда").ShowDialog() != true) return;
        polling?.Cancel();
        await Run(async () => {
            if (state.Device?.Challenge != identity.Challenge || workspace?.Device != view.Device) return;
            await WriteSelection(identity, $"connections/{connection.Id}/remove", new {});
            if (state.Device is not {} current || current.Challenge != identity.Challenge || workspace == null || workspace.Device != view.Device) return;
            var cache = new Dictionary<long,string>(current.ProfileCache ?? new());
            var signatures = new Dictionary<long,string>(current.ProfileSignatures ?? new());
            cache.Remove(connection.Id);
            signatures.Remove(connection.Id);
            var next = current with { ProfileCache = cache, ProfileSignatures = signatures };
            bool active = profile?.Connection == connection.Id;
            if (active) {
                TunnelIntent(false);
                next = next with { Envelope = null, TrustedKey = current.SigningKey, PendingSelection = 0 };
                Save(state with { Device = next, ApplyEntry = false, EntryNotice = null, ResumeAfterUpdate = null });
                profile = null;
            } else Save(state with { Device = next });
            Remember(next, Panel.WithoutConnection(workspace, connection.Id));
            OpenPage(1);
            Message.Text = "Подключение удалено";
            if (active) await Task.Run(() => {
                if (Amnezia.Status() != null) Amnezia.Request("--forget");
            });
        }, wait: true);
    }

    private async Task ChooseConnection(Panel.Workspace selectedWorkspace, Panel.ConnectionItem next,bool connect=false){
        if (next.ProbeExpiresAt.HasValue) ObserveNetwork();
        if (selectionBinding != null || installingUpdate || !SelectableHere(next) || state.Device is not {} device
                || workspace?.Device != selectedWorkspace.Device) return;
        activeProbe?.Cancel();
        bool accepted = selectedWorkspace.Selected == next.Id;
        if (!connect && accepted && profile?.Connection == next.Id) { OpenPage(0); return; }
        bool active = Amnezia.IsActive(Amnezia.Status());
        if (active && new BindingDialog(this, next.Name).ShowDialog() != true) return;
        if (connect && !stopping) manualOff = false;
        if (device.Origin == state.Address && Panel.CachedSelection(device, next.Id,
                DateTimeOffset.UtcNow.ToUnixTimeSeconds()) is {} cached) {
            polling?.Cancel();
            BodyScroll.ScrollToTop();
            await Run(async () => {
                if (state.Device != device) return;
                entryApplyPaused = false;
                selectedEntryIndex = 0;
                choosingConnection = false;
                await SyncDevice(device, CancellationToken.None, expectedConnection:next.Id,
                    keepVpnOn:active || connect, cached:cached);
                if (workspace != null) Remember(cached, workspace with { Selected = next.Id });
            }, wait:true);
            if (state.Device?.PendingSelection == next.Id) _ = Refresh();
            return;
        }
        selectionBinding = device.Challenge;
        selectionAccepted = accepted;
        retrySelection = null;
        BodyScroll.ScrollToTop();
        connectionChoice = next;
        previousRunning = active;
        previousConnection = profile?.Connection ?? selectedWorkspace.Selected ?? 0;
        selectionCancellation = new();
        keepSelectedTunnel = active || connect;
        DeviceStatus.Text = "Сохраняем выбор…";
        polling?.Cancel();
        await LoadSelection(accepted ? null : new {connection=next.Id});
    }

    private async Task ChangeWorkspace(string path, object values)
    {
        await Run(async () => {
            if (state.Device is not {} device) return;
            await Panel.WorkspaceAction(device, path, values);
            Remember(device, await Panel.GetWorkspace(device, CancellationToken.None));
            if (path == "connections") {if(state.GuideStep==2)SetGuide(3);Settings.Visibility=Visibility.Collapsed;detail="";page=1;}

        },wait:true);
    }
    private async Task ChooseDevice(object values, string status)
    {
        if (selectionBinding != null || state.Device is not {} device || installingUpdate) return;
        selectionBinding = device.Challenge;
        selectionAccepted = false;
        DeviceStatus.Text = status;
        polling?.Cancel();
        await LoadSelection(values);
    }

    private async Task LoadSelection(object? selection)
    {
        if (loadingSelection || installingUpdate || state.Device is not {} device || selectionBinding != device.Challenge) return;
        loadingSelection = true;
        var choice = connectionChoice;
        var cancellation = choice == null ? null : selectionCancellation;
        string reading = choice == null ? "Загружаем подключения…" : "Получаем и проверяем профиль VPN…";
        if (selection == null) DeviceStatus.Text = reading;
        Draw();
        try {
            await Run(async () => {
                if (state.Device?.Challenge != device.Challenge) return;
                if (cancellation?.IsCancellationRequested == true) return;
                Envelope? confirmed = null;
                selection ??= retrySelection;
                if (selection != null) {
                    if (choice != null && WriteSelection == (Func<Identity,string,object,Task>)Panel.WorkspaceAction) {
                        try { confirmed = await Panel.SelectProfile(device, choice.Id); }
                        catch (TaskCanceledException) {
                            retrySelection = selection;
                            selectionAccepted = true;
                            throw new IOException("Панель не подтвердила выбор за 8 секунд.");
                        }
                        catch (Panel.ProfileFailure) {
                            retrySelection = selection;
                            selectionAccepted = true; // Retry the atomic selection, not a GET for the old profile.
                            throw;
                        }
                    } else await WriteSelection(device, choice == null ? "device" : "connection", selection);
                    retrySelection = null;
                    selectionAccepted = true;
                    DeviceStatus.Text = choice == null ? "Устройство выбрано. Загружаем подключения…" : reading;
                }
                if (choice != null) {
                    cancellation!.Token.ThrowIfCancellationRequested();
                    entryApplyPaused = false;
                    await SyncDevice(device, cancellation.Token, confirmed, expectedConnection:choice.Id, keepVpnOn:keepSelectedTunnel);
                    if (profile?.Connection != choice.Id)
                        throw new InvalidDataException("Панель ещё не подтвердила профиль");
                    if (workspace != null) Remember(device, workspace with { Selected = choice.Id });
                    selectedEntryIndex = 0;
                    selectionBinding = null;
                    connectionChoice = null;
                    choosingConnection = false;
                    return;
                }
                var fresh = await ReadDevice(device, CancellationToken.None);
                if (fresh?.Device == null || fresh.Connections == null)
                    throw new InvalidDataException("Список подключений пока недоступен");
                Remember(device, fresh);
                page = 1;
                selectionBinding = null;
            }, wait:true);
        } finally {
            if (cancellation?.IsCancellationRequested == true && state.Device?.Challenge == device.Challenge) {
                selectionAccepted = false;
                keepSelectedTunnel = previousRunning;
                await Run(async () => {
                    if (state.Device?.Challenge != device.Challenge) return;
                    if (previousConnection > 0 && previousConnection != choice!.Id)
                        await WriteSelection(device, "connection", new {connection=previousConnection});
                    Message.Text = "Переключение отменено";
                }, wait:true);
            }
            if (choice != null && previousRunning && !selectionAccepted && !exiting && !resetting &&
                selectionBinding == device.Challenge && state.Device?.Challenge == device.Challenge &&
                profile != null && !Amnezia.IsActive(Amnezia.Status())) {
                try { await StartServiceIfWanted(()=>Amnezia.Request("--connect",selectedEntryIndex)); }
                catch(Exception e) { Message.Text="Не удалось восстановить VPN: "+e.Message; }
            }
            loadingSelection = false;
            if (selectionBinding == device.Challenge && selectionAccepted) {
                DeviceStatus.Text = choice == null ? "Устройство выбрано. Не удалось загрузить подключения. Повторим автоматически."
                    : choice.Name + " · " + Message.Text + " Повторим через 5 секунд.";
                nextCheck = DateTime.UtcNow.AddSeconds(5);
            } else {
                selectionBinding = null;
                retrySelection = null;
                connectionChoice = null;
                cancellation?.Dispose();
                selectionCancellation = null;
                nextCheck = DateTime.MinValue;
            }
            Draw();
        }
    }

    private async void CancelConnectionSelection(object sender, RoutedEventArgs args)
    {
        if (selectionCancellation == null || connectionChoice == null) return;
        if (inlineCancel != null) inlineCancel.IsEnabled = false;
        selectionCancellation.Cancel();
        DeviceStatus.Text = "Отменяем переключение…";
        Draw();
        if (!loadingSelection) await LoadSelection(null);
    }

    private async void RetryDeviceLoad(object sender, RoutedEventArgs args) => await LoadSelection(null);
    private async void AddDevice(object sender, RoutedEventArgs args) => await ChooseDevice(new { }, "Создаём устройство…");
    private readonly Dictionary<string,string> newAnswers = new();
    private static bool DrawParameters(W.Panel panel, RouteParameter[]? fields, Dictionary<string,string> answers, Action render) {
        bool complete=true;
        foreach (var field in fields ?? []) {
            panel.Children.Add(new W.TextBlock { Text=field.Name, Margin=new Thickness(0,12,0,4) });
            string? selected=answers.GetValueOrDefault(field.Id);
            complete &= field.Values.Any(v => v.Id == selected);
            var filter = new W.TextBox { ToolTip="Поиск · " + field.Name, MinHeight=36 };
            System.Windows.Automation.AutomationProperties.SetName(filter, "Поиск · " + field.Name);
            panel.Children.Add(new W.TextBlock { Text="Поиск", FontSize=13 });
            panel.Children.Add(filter);
            var filters = new W.WrapPanel();
            var options = new W.StackPanel();
            panel.Children.Add(filters);
            panel.Children.Add(options);
            var active = new Dictionary<string, string>();
            var rows = field.Values.Select(value => (Value:value, Button:
                Row(panel,value.Name,string.Join(" · ", new[]{value.Provider,value.Country}.Where(s=>!string.IsNullOrEmpty(s))),
                    "routes",selected==value.Id?"✓":"○",
                    ()=>{answers[field.Id]=value.Id;render();},selected==value.Id,value.Warning))).ToArray();
            int offset = Array.FindIndex(field.Values, v => v.Id == selected) / 5 * 5;
            var empty = new W.TextBlock { Text="Ничего не найдено" };
            var previous = new W.Button { Content="Предыдущие" };
            var next = new W.Button { Content="Следующие" };
            panel.Children.Add(empty);
            panel.Children.Add(previous);
            panel.Children.Add(next);
            void ShowPage() {
                int count=0;
                foreach(var row in rows) {
                    var item = row.Value;
                    bool match = $"{item.Name} {item.Provider} {item.Country}".Contains(filter.Text.Trim(),StringComparison.OrdinalIgnoreCase)
                        && (!active.TryGetValue("Страна",out var country) || item.Country == country)
                        && (!active.TryGetValue("Провайдер",out var provider) || item.Provider == provider);
                    row.Button.Visibility=Visible(match && count>=offset && count<offset+5);
                    if(match) count++;
                }
                empty.Visibility=Visible(count==0);
                previous.Visibility=Visible(offset>0);
                next.Visibility=Visible(count>offset+5);
            }
            void Category(string title, Func<ParameterValue,string?> key) {
                var values = field.Values.Select(key).OfType<string>().Where(v=>v.Length>0).Distinct().OrderBy(v=>v).ToArray();
                if (values.Length==0) return;
                var chip = new W.Button {Content=title+" ⌄"};
                filters.Children.Add(chip);
                chip.Click+=(_,_)=>{
                    options.Children.Clear();
                    if (Equals(options.Tag,title)) { options.Tag=null; return; }
                    options.Tag=title;
                    var query=new W.TextBox { ToolTip="Поиск · "+title };
                    options.Children.Add(query);
                    var list=new W.StackPanel();
                    options.Children.Add(list);
                    foreach(var value in values.Prepend("")) {
                        var button=new W.Button {Content=value.Length==0?"Все":value};
                        button.Click+=(_,_)=>{
                            if(value.Length==0) active.Remove(title); else active[title]=value;
                            chip.Content=(value.Length==0?title:value)+" ⌄";
                            options.Children.Clear(); options.Tag=null; offset=0; ShowPage();
                        };
                        list.Children.Add(button);
                    }
                    int first=0;
                    var back=new W.Button {Content="Назад · "+title};
                    var more=new W.Button {Content="Ещё · "+title};
                    options.Children.Add(back);
                    options.Children.Add(more);
                    void FilterOptions() {
                        int count=0;
                        foreach(W.Button option in list.Children) {
                            bool match=option.Content.ToString()!.Contains(query.Text.Trim(),StringComparison.OrdinalIgnoreCase);
                            option.Visibility=Visible(match && count>=first && count<first+5);
                            if(match) count++;
                        }
                        back.Visibility=Visible(first>0);
                        more.Visibility=Visible(count>first+5);
                    }
                    query.TextChanged+=(_,_)=>{first=0;FilterOptions();};
                    back.Click+=(_,_)=>{first-=5;FilterOptions();};
                    more.Click+=(_,_)=>{first+=5;FilterOptions();};
                    FilterOptions();
                };
            }
            Category("Страна", v=>v.Country);
            Category("Провайдер", v=>v.Provider);
            filter.TextChanged+=(_,_)=>{offset=0; ShowPage();};
            previous.Click+=(_,_)=>{offset-=5; ShowPage();};
            next.Click+=(_,_)=>{offset+=5; ShowPage();};
            ShowPage();
        }
        return complete;
    }
    private Panel.RouteItem? newRoute;
    private void DeviceContext(object sender,RoutedEventArgs args){
        if(workspace?.Device==null)return;
        ShowDetail("devices","Мои устройства");Row(DetailContent,workspace.Name??"Устройство","Выбрано","desktop","✓",()=>OpenPage(1),true);
        var change=new W.Button{Content="Сменить устройство"};change.Click+=Reset;DetailContent.Children.Add(change);
    }
    private Action? renderNewRoutes;
    private bool creating;
    private Guid creationId;
    private string? creationInput;
    private void FilterNewRoutes(object sender,W.TextChangedEventArgs args)=>renderNewRoutes?.Invoke();
    private void NewConnection(object sender,RoutedEventArgs args){
        if(workspace is not { CanCreateConnection:true, Routes:{Length:>0} options })return;
        ShowDetail("new","Новое подключение");
        newRoute=options[0]; newAnswers.Clear();creationInput=null;
        renderNewRoutes=null;RouteSearch.Clear();RouteSearch.Visibility=Visible(options.Length>1);
        NewProfileName.Text=newRoute.Name;
        void Render(){
            AvailableRouteRows.Children.Clear();
            foreach(var r in options.Where(r=>r.Name.Contains(RouteSearch.Text.Trim(),StringComparison.CurrentCultureIgnoreCase))){
                Row(AvailableRouteRows,r.Name,r.Validation=="request"?"По запросу":"", "routes",newRoute.Id==r.Id?"✓":"○",()=>{
                    if(newRoute.Id!=r.Id)newAnswers.Clear();
                    if(string.IsNullOrWhiteSpace(NewProfileName.Text)||NewProfileName.Text==newRoute.Name)NewProfileName.Text=r.Name;
                    newRoute=r;Render();
                },newRoute.Id==r.Id);
            }
            if(AvailableRouteRows.Children.Count==0)AvailableRouteRows.Children.Add(new W.TextBlock{Text="Маршруты не найдены"});
            SubmitNew.Content=newRoute.Validation=="request"?"Отправить заявку":"Создать подключение";
            SubmitNew.IsEnabled=DrawParameters(AvailableRouteRows,newRoute.Parameters,newAnswers,Render);
        }
        renderNewRoutes=Render;Render();
    }
    private async void AddConnection(object sender,RoutedEventArgs args){
        if(creating || newRoute==null || !SubmitNew.IsEnabled || workspace?.CanCreateConnection!=true)return;
        creating=true;NewProfileForm.IsEnabled=false;CreateProgress.Visibility=Visibility.Visible;
        var name=NewProfileName.Text.Trim();
        var key=JsonSerializer.Serialize(new{newRoute.Id,name,newAnswers});
        if(key!=creationInput){creationId=Guid.NewGuid();creationInput=key;}
        SubmitNew.Content=newRoute.Validation=="request"?"Отправляем заявку…":"Создаём подключение…";
        try {await ChangeWorkspace("connections",new {request=creationId,preset=newRoute.Id,parameters=newAnswers,name});}
        finally{creating=false;CreateProgress.Visibility=Visibility.Collapsed;NewProfileForm.IsEnabled=true;renderNewRoutes?.Invoke();}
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
    private void TrafficPage(bool kill){
        if(!kill && state.GuideStep==3)SetGuide(4);
        if(!kill && profile?.TrafficAccess=="hidden")return;
        if(!kill && profile?.TrafficAccess=="read"){
            ShowDetail("traffic-read","Правила трафика");
            var rule=profile.TrafficPresets?.FirstOrDefault(x=>x.Id==profile.DefaultTrafficPreset)?.Separate();
            DetailValue(DetailContent,"По умолчанию",rule?.Name??"Нет правила");
            if(rule!=null) TrafficDialog.ShowLists(DetailContent,rule);
            return;
        }
        ShowDetail(kill?"kill":"traffic",kill?"Kill Switch":"Правила трафика");
        string binding=state.Device?.Challenge??"local";
        var editor=new TrafficDialog(state.Traffic??new TrafficPolicy(),profile?.TrafficPresets??[],
            profile?.PersonalTemplates??[],state.LocalTemplates?.GetValueOrDefault(binding)??[],state.Device,items=>{
                var stored=new Dictionary<string,TrafficPolicy[]>(state.LocalTemplates??new());
                stored[binding]=items; Save(state with{LocalTemplates=stored});
            },kill);
        var refreshRules=new W.Button{Content="↻",Style=(Style)FindResource("Quiet"),ToolTip="Обновить шаблоны"};
        System.Windows.Automation.AutomationProperties.SetName(refreshRules,"Обновить шаблоны");
        refreshRules.Click+=async (_,_)=>{
            refreshRules.IsEnabled=false;
            try{await RefreshWithUpdates();if(profile!=null && health=="up") editor.UpdateTemplates(profile.TrafficPresets??[],profile.PersonalTemplates??[]);}
            finally{refreshRules.IsEnabled=true;}
        };
        DetailAction.Children.Add(refreshRules);
        editor.CloudChanged+=items=>{
            if(profile?.Challenge!=binding)return;
            profile=profile with {PersonalTemplates=items};
            _=ManualCatalog();
        };
        editor.Navigated+=(title,back)=>{DetailTitle.Text=title;BackDetail.Content="‹  "+back;BodyScroll.ScrollToTop();AnimatePage(1);};
        void Result(bool ok,string text) {
            SettingsMenu();
            var dialog=new NoticeDialog(this,ok?"Правила применены":"Не удалось применить правила",text,false);
            dialog.SourceLabel.Text="Правила трафика";
            dialog.Confirm.Content="Понятно";
            dialog.ShowDialog();
        }
        editor.Invalid+=reason=>Result(false,reason);
        editor.Saved+=async (_,_)=>{
            bool success=false;
            editor.IsEnabled=false;
            await Run(async()=>{
                if((state.Device?.Challenge??"local")!=binding || (!kill && profile?.TrafficAccess is ("read" or "hidden")))
                    throw new InvalidDataException("Права или подключение изменились. Откройте настройки заново.");
                int index=profile==null?0:Amnezia.PreparedEntryIndex(profile)??0;
                bool active=Amnezia.IsActive(Amnezia.Status());
                var old=state.Traffic;
                var custom=state.CustomTraffic;
                var source=state.TrafficSource;
                var policy=kill ? (old ?? new TrafficPolicy()) with { KillSwitch=editor.Result.KillSwitch } : editor.Result;
                Vault.Save(state=state with{Traffic=policy, CustomTraffic=!kill || state.OwnsTraffic, TrafficSource=kill ? source : Saved.Source(policy,profile)});
                try{if(active)await StartServiceIfWanted(()=>Amnezia.Request("--connect",index));}
                catch{Vault.Save(state=state with{Traffic=old,CustomTraffic=custom,TrafficSource=source});editor.Restore(old??new TrafficPolicy());throw;}
                success=true;
            },true);
            editor.IsEnabled=true;
            if(!kill && IsVisible)Result(success,success?"Настройки трафика сохранены.":string.IsNullOrWhiteSpace(Message.Text)?"Клиент занят обновлением.":Message.Text);
        };
        DetailContent.Children.Add(editor);
    }

    private string detail="";
    private void AnimatePage(int direction){
        if (!SystemParameters.ClientAreaAnimation) return;
        var duration=TimeSpan.FromMilliseconds(250);
        var translate=new TranslateTransform();Body.RenderTransform=translate;
        var ease=new QuadraticEase{EasingMode=EasingMode.EaseOut};
        translate.BeginAnimation(TranslateTransform.XProperty,new DoubleAnimation(20*direction,0,duration){EasingFunction=ease});
        Body.BeginAnimation(OpacityProperty,new DoubleAnimation(.45,1,duration){EasingFunction=ease});
    }
    private static W.Image NavigationIcon(FrameworkElement owner,string key,int size) => new(){
        Source=(ImageSource)owner.FindResource("Icon"+key),Width=size,Height=size,IsHitTestVisible=false
    };
    internal static W.Button Row(W.Panel panel,string title,string sub,string icon,string end,Action action,bool selected=false,bool warning=false){
        var b=new W.Button{HorizontalContentAlignment=HorizontalAlignment.Stretch,Padding=new Thickness(0),Background=Brushes.Transparent,Margin=new Thickness(0,3,0,3)};
        var fill=new SolidColorBrush(selected?Color.FromRgb(52,40,63):Color.FromRgb(27,25,34));
        var stroke=new SolidColorBrush(selected?Color.FromRgb(165,116,206):Color.FromRgb(53,49,63));
        var border=new W.Border{Background=fill,BorderBrush=stroke,BorderThickness=new Thickness(1),CornerRadius=new CornerRadius(14),Padding=new Thickness(10)};
        var dock=new W.DockPanel{MinHeight=32};border.Child=dock;b.Content=border;
        var lead=new W.Border{Width=32,Height=32,CornerRadius=new CornerRadius(9),Background=new SolidColorBrush(Color.FromRgb(42,37,48)),
            Child=NavigationIcon(panel,icon,17)};
        W.DockPanel.SetDock(lead,W.Dock.Left);dock.Children.Add(lead);
        var trail=new W.TextBlock{Text=end,VerticalAlignment=VerticalAlignment.Center};W.DockPanel.SetDock(trail,W.Dock.Right);dock.Children.Add(trail);
        var copy=new W.StackPanel{Margin=new Thickness(10,0,8,0),VerticalAlignment=VerticalAlignment.Center};dock.Children.Add(copy);
        copy.Children.Add(new W.TextBlock{Text=title,FontSize=15,FontWeight=FontWeights.SemiBold});
        if(sub.Length>0)copy.Children.Add(new W.TextBlock{Text=sub,FontSize=12,Foreground=Brushes.Silver,Margin=new Thickness(0,3,0,0)});
        if (warning) {
            const string hint = "⚠  Возможны перебои";
            copy.Children.Add(new W.TextBlock{Text=hint,FontSize=12,Foreground=new SolidColorBrush(Color.FromRgb(255,198,92)),Margin=new Thickness(0,3,0,0)});
            System.Windows.Automation.AutomationProperties.SetHelpText(b,hint);
        }
        System.Windows.Automation.AutomationProperties.SetName(b,title);
        b.Click+=(_,e)=>{if(ReferenceEquals(e.OriginalSource,b))action();};panel.Children.Add(b);return b;
    }
    internal static W.Button DestructiveButton(W.Panel parent,string title,Action action) {
        var b=new W.Button{Content="⌫   "+title,HorizontalContentAlignment=HorizontalAlignment.Left,
            Style=(Style)parent.FindResource("Quiet"),Foreground=new SolidColorBrush(Color.FromRgb(255,179,172))};
        System.Windows.Automation.AutomationProperties.SetName(b,title);
        b.Click+=(_,_)=>action();parent.Children.Add(b);return b;
    }
    internal static W.TextBlock DetailValue(W.Panel parent,string label,string value){
        var row=new W.Grid();
        row.ColumnDefinitions.Add(new W.ColumnDefinition{Width=new GridLength(2,GridUnitType.Star)});
        row.ColumnDefinitions.Add(new W.ColumnDefinition{Width=new GridLength(3,GridUnitType.Star)});
        row.Children.Add(new W.TextBlock{Text=label,TextWrapping=TextWrapping.Wrap,FontSize=12,Foreground=Brushes.Silver,VerticalAlignment=VerticalAlignment.Center});
        var text=new W.TextBlock{Text=value,FontSize=12,FontFamily=new FontFamily("Consolas"),TextAlignment=TextAlignment.Right};
        W.Grid.SetColumn(text,1);row.Children.Add(text);
        parent.Children.Add(new W.Border{Child=row,BorderThickness=new Thickness(0,0,0,1),BorderBrush=new SolidColorBrush(Color.FromRgb(53,49,63)),Padding=new Thickness(0,12,0,12)});return text;
    }
    private void ShowDetail(string key,string title){
        DetailAction.Children.Clear();detail=key;Settings.Visibility=Visibility.Visible;DetailTitle.Text=title;DetailContent.Children.Clear();
        BackDetail.Content=key=="route"?"‹  VPN":key is "new" or "devices" or "remove"?"‹  Подключения":key=="event"?"‹  Журнал":"‹  Настройки";
        BackDetail.Visibility=Visible(key!="settings");
        BackendSettings.Visibility=Visible(key=="backend");UpdateSettings.Visibility=Visible(key=="updates");
        NewProfileForm.Visibility=Visible(key=="new");
        BodyScroll.ScrollToTop();Draw();AnimatePage(1);
    }
    private void SettingsMenu(){
        ShowDetail("settings","Настройки");
        if(profile?.TrafficAccess!="hidden") Row(DetailContent,"Правила трафика",state.Traffic?.Name??"Свои правила","routes","›",()=>TrafficPage(false));
        Row(DetailContent,"Kill Switch",state.Traffic?.KillSwitch==true?"Включён":"Выключен","shield","›",()=>TrafficPage(true));
        Row(DetailContent,"Журнал клиента","Туннель, сеть и API","log","›",()=>OpenJournal(this,new RoutedEventArgs()));
        string version=typeof(MainWindow).Assembly.GetName().Version!.ToString(3);
        Row(DetailContent,"Обновления","VakaVPN "+version,"refresh","›",()=>{
            ShowDetail("updates","Обновления");
            DetailValue(DetailContent,"Установлена",version);
            latestVersion = DetailValue(DetailContent,"Последняя доступная версия","");
            RefreshVersion();
        });
        Row(DetailContent,"Панель управления",new Uri(state.Address).Host,"link","›",OpenBackend);
        Row(DetailContent,"Автозапуск","Приложение и VPN","refresh","›",StartupSettings);
        if(profile?.CanSwitch==true) Row(DetailContent,"Маршруты","Выбрать маршрут","routes","›",OpenRouteCatalog);
        if (state.Device != null)
            Row(DetailContent, "Выйти из аккаунта", "", "link", "›", () => _ = ResetIdentity(true));
    }
    private void OpenBackend(){ShowDetail("backend","Панель управления");Address.Text=state.Address;}
    private void BackFromDetail(object s,RoutedEventArgs e){
        if(detail=="traffic" && DetailContent.Children.OfType<TrafficDialog>().FirstOrDefault()?.Back()==true)return;
        if(detail=="complaint"){ShowRoute(s,e);return;}
        if(detail=="entries"){ShowRoute(s,e);return;}
        if(detail=="parameters")OpenRouteCatalog();
        else if(detail=="route")OpenPage(0);
        else if(detail is "new" or "devices" or "remove")OpenPage(1);
        else if(detail=="event")OpenJournal(s,e);
        else SettingsMenu();
    }
    private void OpenSettings(object s,RoutedEventArgs e) {
        if(s!=Gear){OpenBackend();return;}
        if(Settings.IsVisible){OpenPage(page);AnimatePage(-1);}else SettingsMenu();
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
    internal Func<Task<(Version Version, Release? Update)>> QueryRelease = Updates.Latest;

    private W.TextBlock? latestVersion;
    private Version? checkedVersion;
    private void RefreshVersion()
    {
        if (latestVersion == null || detail != "updates") return;
        var latest = new[] { checkedVersion, Updates.ParseTag(workspace?.ClientRelease),
            Updates.ParseTag(profile?.ClientRelease), Updates.ParseTag(hintedTag) }.Max();
        latestVersion.Text = latest?.ToString(3) ?? (checkingUpdate ? "Проверяем…" : "Не удалось узнать");
    }

    private string? hintedTag;
    private DateTime hintRetry;
    private void ObserveRelease(string? tag)
    {
        RefreshVersion();
        if (tag == null || Updates.ParseTag(tag) < Updates.ParseTag(hintedTag) ||
            Updates.ParseTag(tag) <= checkedVersion || !Updates.IsNewer(tag, typeof(MainWindow).Assembly.GetName().Version!)) return;
        bool coolingDown=hintedTag == tag && DateTime.UtcNow < hintRetry;
        hintedTag=tag;
        RefreshVersion();
        UpdateNote.Text = "Панель сообщает о версии " + tag;
        if(!installingUpdate && !checkingUpdate) InstallUpdateButton.Content="Обновить VakaVPN до "+tag;
        InstallUpdateButton.Visibility=Visibility.Visible;
        if (available != null && Updates.ParseTag(tag) > Updates.ParseTag("v"+available.Asset.Version))
            available = null;
        if(checkingUpdate || installingUpdate || available?.Asset.Version==tag[1..] || coolingDown)return;
        hintRetry = DateTime.UtcNow.AddMinutes(2);
        _ = CheckUpdates(false);
    }

    private async Task CheckUpdates(bool manual, bool install = false)
    {
        if (checkingUpdate || installingUpdate) return;
        checkingUpdate = true;
        RefreshVersion();
        VersionAction.IsEnabled = InstallUpdateButton.IsEnabled = false;
        if(hintedTag!=null || manual || available!=null) UpdateActivity("Проверяем GitHub…");
        nextUpdate = DateTime.UtcNow.AddHours(4);
        try {
            if (manual) UpdateNote.Text = "Проверяем GitHub…";
            VakaVPN.Updates.Cleanup();
            var found = await QueryRelease();
            if (found.Version < checkedVersion || found.Version < Updates.ParseTag(hintedTag))
                throw new InvalidDataException("Список релизов ещё не обновился.");
            checkedVersion = found.Version;
            available = found.Update;
            hintedTag = null;
            RefreshVersion();
            InstallUpdateButton.Visibility = Visible(available != null || hintedTag != null);
            UpdateNote.Text = available != null ? "Обновление готово к загрузке." : "Обновлений нет.";
            if (available != null) {
                InstallUpdateButton.Content = "Установить VakaVPN " + available.Asset.Version;
                if (install || (!manual && !busy && DateTime.UtcNow >= retryAutoInstall))
                    await ApplyUpdate();
                else if (manual) retryAutoInstall = nextUpdate;
            }
        } catch {
            // Keep the last signed offer visible for retry. Never install it on a failed check.
            nextUpdate = retryAutoInstall = DateTime.UtcNow.AddMinutes(5);
            UpdateNote.Text = "Не удалось подтвердить последнюю версию на GitHub. Повторите проверку.";
            if (install) Message.Text = UpdateNote.Text;
        } finally {
            checkingUpdate = false;
            RefreshVersion();
            if (!installingUpdate) EndUpdateActivity();
        }
    }

    private async void InstallUpdate(object s, RoutedEventArgs e) => await CheckUpdates(true, install:true);
    private void UpdateActivity(string caption,int? percent=null){
        InstallUpdateButton.Content=VersionAction.Content=caption;
        InstallUpdateButton.IsEnabled=VersionAction.IsEnabled=false;
        UpdateProgress.Visibility=Visibility.Visible;UpdateProgress.IsIndeterminate=!percent.HasValue;
        UpdateProgress.Value=percent??0;
    }
    private void EndUpdateActivity(){
        UpdateProgress.Visibility=Visibility.Collapsed;
        InstallUpdateButton.IsEnabled=VersionAction.IsEnabled=true;
        if(available!=null || hintedTag!=null)InstallUpdateButton.Content="Установить VakaVPN "+(hintedTag?.TrimStart('v')??available?.Asset.Version);
        VersionAction.Content="Проверить обновления";
    }
    private async Task ApplyUpdate()
    {
        if (available == null || installingUpdate || resetting) return;
        installingUpdate = true; UpdateActivity("Загрузка…");
        retryAutoInstall = DateTime.UtcNow.AddHours(4);
        try {
            Message.Text = "Скачиваем и проверяем обновление…";
            await VakaVPN.Updates.Begin(available,new Progress<int>(p=>{if(installingUpdate)UpdateActivity($"Загрузка · {p}%",p);}), () => !IsVisible);
            Save(state with {ResumeAfterUpdate=ResumeMarker(stopping || manualOff, Amnezia.Status())});
            ExitClient();
        } catch(Exception error) {
            var reason=VakaVPN.Updates.RecordFailure(error,"Подготовка обновления",available?.Asset.Version??"?",typeof(MainWindow).Assembly.GetName().Version!.ToString(3),state);
            Message.Text="Не удалось обновить VakaVPN. "+reason;
        }
        finally { installingUpdate = false; EndUpdateActivity(); }
    }
    private async void Reset(object s, RoutedEventArgs e) => await ResetIdentity(false);

    private async Task ResetIdentity(bool logout)
    {
        if (state.Device is not {} device || resetting || installingUpdate) return;
        resetting = true;
        try {
            var confirmation = logout
                ? new BindingDialog(this, "Выйти из аккаунта?", "VPN отключится. Устройства и подключения сохранятся в аккаунте.", "Выйти")
                : new BindingDialog(this, device.Name, device.Envelope == null);
            if (confirmation.ShowDialog() != true) return;
            polling?.Cancel();
            Message.Text = "Сбрасываем привязку…";
            await Run(async () => {
                if (state.Device?.Challenge != device.Challenge) return;
                if (Amnezia.Status() != null) await Task.Run(() => Amnezia.Request("--forget"));
                TunnelIntent(false);
                Save(state with { Device = null, EntryNotice = null, ApplyEntry = false, ResumeAfterUpdate = null, Session = null });
                workspace = null;
                choosingConnection = false;
                profile = null;
                Settings.Visibility = Visibility.Collapsed;
                health = "checking";
                nextCheck = DateTime.MinValue;
                Message.Text = logout ? "Вы вышли из аккаунта" : "Привязка сброшена. Войдите в кабинет для нового кода.";
                if (logout) {
                    Draw();
                    try { await Panel.WorkspaceAction(device, "logout", new {}); }
                    catch (Exception) { Message.Text = "Вы вышли на этом устройстве. Панель пока не подтвердила завершение сеанса."; }
                }
            }, wait: true);
            if (Setup.IsVisible) SignIn.Focus();
        } finally { resetting = false; }
    }
    private void OpenJournal(object sender, RoutedEventArgs args)
    {
        ShowDetail("journal","Журнал");
        var body=DetailContent;
        var export=new W.Button{Content="Экспорт",Style=(Style)FindResource("Quiet"),HorizontalAlignment=HorizontalAlignment.Right};
        DetailAction.Children.Add(export);
        export.Click += (_,_)=>{
            var save = new Microsoft.Win32.SaveFileDialog { FileName="VakaVPN-log.txt", Filter="Текст (*.txt)|*.txt" };
            if (save.ShowDialog(this) == true) {
                try { File.WriteAllText(save.FileName,ClientJournal.Export()); }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { export.Content="Не удалось сохранить. Повторить"; }
            }
        };
        var view = new JournalView(ClientJournal.Read(), journalQuery, journalCategory,
            (query, category) => { journalQuery = query; journalCategory = category; }, entry => {
                ShowDetail("event", entry.Category == "API" ? "Вызов API" : "Событие VPN");
                DetailContent.Children.Add(new W.TextBlock { Text=entry.Title, FontSize=18,
                    FontWeight=FontWeights.SemiBold, Margin=new Thickness(0,8,0,6) });
                if (entry.Time.Length > 0) DetailValue(DetailContent, "Время", entry.Time);
                if (entry.Category == "API" && entry.Title.Split(' ', 2) is [var method, var path]) {
                    DetailValue(DetailContent, "Метод", method);
                    DetailValue(DetailContent, "Путь", path);
                }
                foreach (string value in entry.Details) {
                    if (value.StartsWith("ID ")) DetailValue(DetailContent, "Request ID", value[3..]);
                    else if (value.EndsWith(" мс")) DetailValue(DetailContent, "Длительность", value);
                    else DetailValue(DetailContent, value == entry.Status ? "Результат" : "Подробности", value);
                }
            });
        void Fit(object? sender, EventArgs args) {
            if (!view.IsLoaded) return;
            double top = view.TranslatePoint(new Point(), BodyScroll).Y + BodyScroll.VerticalOffset;
            double height = Math.Max(170, BodyScroll.ActualHeight - top - 8);
            if (double.IsNaN(view.Height) || Math.Abs(view.Height-height) > 1) view.Height = height;
        }
        view.Loaded += Fit;
        BodyScroll.SizeChanged += Fit;
        view.Unloaded += (_,_) => BodyScroll.SizeChanged -= Fit;
        body.Children.Add(view);
    }

    private string journalQuery="", journalCategory="Все";

    private static string EntryHost(string config) => config.StartsWith('{') ? Amnezia.ProxyEndpoint(config).Host :
        System.Text.RegularExpressions.Regex.Match(config, @"(?im)^\s*Endpoint\s*=\s*(\[[^\]]+\]|[a-zA-Z0-9.:-]+):[0-9]+\s*$").Groups[1].Value.Trim('[',']');

    private int selectedEntryIndex;
    private void PickEntry(object sender,RoutedEventArgs args){
        if(profile==null)return;
        ShowDetail("entries","Вход VPN");BackDetail.Content="‹  Текущее подключение";
        var endpoints=new[]{PanelEndpoint(profile.Config)}.Concat(profile.Relays??[]).ToArray();
        for(int i=0;i<endpoints.Length;i++){
            int index=i;
            Row(DetailContent,i==0?"Основной вход":"Резервный вход "+i,endpoints[i],"routes",i==selectedEntryIndex?"✓":"○",
                ()=>{selectedEntryIndex=index;ShowRoute(sender,args);},i==selectedEntryIndex);
        }
    }
    private static string PanelEndpoint(string config) {
        if(config.StartsWith('{')) {
            var (_,host,port)=Amnezia.ProxyEndpoint(config);
            return host.Contains(':') ? $"[{host}]:{port}" : $"{host}:{port}";
        }
        return System.Text.RegularExpressions.Regex.Match(config,@"(?im)^\s*Endpoint\s*=\s*(\S+)\s*$").Groups[1].Value;
    }

    private void ShowRoute(object sender, RoutedEventArgs args)
    {
        if (profile == null) return;
        int index=Amnezia.IsActive(Amnezia.Status()) ? Amnezia.PreparedEntryIndex(profile)??0 : selectedEntryIndex;
        string config=Amnezia.ForEntry(profile.Config, index==0||index>(profile.Relays?.Length??0)?null:profile.Relays![index-1]);
        var endpoint=PanelEndpoint(config);
        if(state.GuideStep==6)SetGuide(7);
        ShowDetail("route","Текущее подключение");
        Row(DetailContent,profile.ConnectionName??profile.Device,Route.Text,"link","›",()=>OpenPage(1));
        foreach(var (label,value) in new[]{("Адрес входа",endpoint),("Адрес выхода",profile.ExitAddress),("Протокол",Amnezia.ProtocolName(profile.Protocol))}){
            DetailValue(DetailContent,label,string.IsNullOrEmpty(value)?"Нет данных":value);
        }
        RouteSessionDetails(profile);
    }

    private void DisplayElapsed()
    {
        if (!seconds.IsEnabled || state.Session is not {} session) return;
        var elapsed = DateTimeOffset.UtcNow - session.Since;
        if (elapsed < TimeSpan.Zero) elapsed=TimeSpan.Zero;
        Duration.Text = " · "+(elapsed.TotalHours>=1 ? (int)elapsed.TotalHours+elapsed.ToString(@"\:mm\:ss") : elapsed.ToString(@"mm\:ss"));
    }

    private volatile bool manualOff;
    private volatile int stopVersion;

    private bool CanDisconnect(ServiceControllerStatus? status) =>
        stopping || targetOn || changingTunnel || Amnezia.IsActive(status);

    // All starts (including route changes and probe recovery) must respect a later stop.
    private Task StartServiceIfWanted(Action start)
    {
        int version = stopVersion;
        return Task.Run(() => {
            if (manualOff || version != stopVersion || exiting) return;
            try { start(); }
            finally {
                // A service start or UAC prompt may already have been in flight.
                if (manualOff && Amnezia.IsActive(Amnezia.Status())) Amnezia.Request("--disconnect");
            }
        });
    }

    private async Task DisconnectNow()
    {
        if (stopping) return;
        stopping = manualOff = true;
        stopVersion++;
        keepSelectedTunnel = previousRunning = false;
        switchSequence++;
        switchOperation = null;
        undoing = false;
        awaitingPresetConnection = null;
        targetRoute = null;
        targetPreset = null;
        changingTunnel = false;
        // Never queue a local stop behind panel I/O, installation or a profile switch.
        var stop = Task.Run(() => {
            if (Amnezia.IsActive(Amnezia.Status())) Amnezia.Request("--disconnect");
        });
        try {
            TunnelIntent(false);
            activeProbe?.Cancel();
            polling?.Cancel();
            if (state.ResumeAfterUpdate != null) Save(state with {ResumeAfterUpdate=null});
            Draw();
        } catch (Exception ex) {
            ClientJournal.Record("VPN · Не удалось сохранить состояние отключения: " + ex.Message);
        }
        try {
            await stop;
            if (!exiting) Message.Text = "";
        } catch (Exception ex) {
            if (!exiting) Message.Text = "Не удалось отключить VPN. " + ex.Message;
        } finally {
            stopping = false;
            if (!exiting) Draw();
        }
    }

    private async void Toggle(object s, RoutedEventArgs e)
    {
        if (CanDisconnect(Amnezia.Status())) { await DisconnectNow(); return; }
        if(switchOperation.HasValue){if(!undoing)UndoPreset(s,e);return;}
        await SetTunnelEnabled(true);
    }

    private async Task SetTunnelEnabled(bool enabled)
    {
        if (!enabled) { await DisconnectNow(); return; }
        if (CanDisconnect(Amnezia.Status()) || CurrentUnavailable || installingUpdate || exiting) return;
        int version = stopVersion;
        manualOff=false;
        activeProbe?.Cancel();
        polling?.Cancel();
        changingTunnel = true;
        Orbit.Update(true, false, false);
        int selectedIndex=selectedEntryIndex;
        string endpoint=profile==null?"":EntryHost(Amnezia.ForEntry(profile.Config, selectedIndex>0 && selectedIndex<=profile.Relays.Length?profile.Relays[selectedIndex-1]:null));
        ClientJournal.Record("VPN · Запрошено переключение"+(endpoint.Length>0?" · Вход "+endpoint:""));
        TunnelIntent(true);
        int index = selectedEntryIndex;
        Draw();
        try {
            await Run(async () => {
                if (version != stopVersion || exiting || Amnezia.IsActive(Amnezia.Status())) return;
                try { await StartServiceIfWanted(() => Amnezia.Request("--connect", index)); }
                catch(Win32Exception ex) when(ex.NativeErrorCode==1223){if (version == stopVersion) TunnelIntent(false);throw;}
                catch {
                    if(version == stopVersion && profile is {} failed && state.Device is {} d){
                        ClientFeedback.Enqueue(d,"diagnostics",new {connection=failed.Connection,context=failed.DiagnosticContext,@event=Guid.NewGuid(),platform="windows",version=typeof(MainWindow).Assembly.GetName().Version!.ToString(3),reason="tunnel_start",attempts=1,seconds=0,occurred=DateTimeOffset.UtcNow.ToUnixTimeSeconds()});
                        if(Amnezia.PreparedEntryIndex(failed)==null)TunnelIntent(false);
                    }
                    throw;
                }
            }, wait: true);
        }
        finally {
            if (version == stopVersion) changingTunnel = false;
            if (!exiting) Draw();

        }
    }
}
