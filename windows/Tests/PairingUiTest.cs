using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using VakaVPN;
using Forms = System.Windows.Forms;
using ServiceControllerStatus = System.ServiceProcess.ServiceControllerStatus;

internal static class PairingUiTest
{
    internal static void Run(Identity paired)
    {
        if (Environment.GetEnvironmentVariable("GITHUB_ACTIONS") != "true")
            throw new InvalidOperationException("Run the pairing UI test in a disposable Actions job.");
        const string raw = "{\"issued\":123,\"connection\":42}";
        if (VakaVPN.Panel.ProfileHash(raw) != "69b12bb082649dbf8123adb5a9a0f7d493c40345c339ecdf1269acea3ecb76a1" ||
            System.Text.Encoding.UTF8.GetString(Convert.FromBase64String(VakaVPN.Panel.RestorePayload(raw, 456))) != raw.Replace("123","456"))
            throw new Exception("Profile cache wire format mismatch");
        Exception? error = null;
        var thread = new Thread(() => {
            try { Exercise(paired); } catch (Exception e) { error = e; }
        }) { IsBackground = true };
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        if (!thread.Join(TimeSpan.FromSeconds(30))) throw new TimeoutException("Reset dialog did not complete.");
        if (error != null) throw new Exception("Reset UI regression", error);
    }

    private static Forms.ContextMenuStrip OpenTrayMenu(MainWindow window)
    {
        var field=typeof(MainWindow).GetField("tray",System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)!;
        var icon=(Forms.NotifyIcon)field.GetValue(window)!;
        var menu=icon.ContextMenuStrip ?? throw new Exception("Tray icon has no right-click menu");
        menu.Show(new System.Drawing.Point(20,20));
        if (!menu.Visible) throw new Exception("Tray menu did not open");
        return menu;
    }

    private static void ClickTrayAction(MainWindow window,string caption)
    {
        var menu=OpenTrayMenu(window);
        var item=menu.Items.OfType<Forms.ToolStripMenuItem>().Single(i=>i.Text==caption);
        if (!item.Enabled) throw new Exception("Tray action is unavailable: "+caption);
        item.PerformClick();
        if (!menu.IsDisposed) menu.Close();
    }

    private static void WaitForTunnel(MainWindow window, ServiceControllerStatus expected)
    {
        var frame=new DispatcherFrame();
        var deadline=DateTime.UtcNow.AddSeconds(12);
        var dial=(OrbitDial)window.FindName("Orbit");
        var changing = typeof(MainWindow).GetField("changingTunnel",System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)!;
        bool Ready() => Amnezia.Status()==expected && dial.Action.IsEnabled && !(bool)changing.GetValue(window)! &&
            (expected!=ServiceControllerStatus.Stopped || Equals(dial.Action.Content,"Подключить VPN"));
        var timer=new DispatcherTimer(TimeSpan.FromMilliseconds(50), DispatcherPriority.Background, (_,_)=>{
            if (Ready() || DateTime.UtcNow>=deadline) frame.Continue=false;
        },window.Dispatcher);
        Dispatcher.PushFrame(frame);
        timer.Stop();
        if (!Ready() || window.IsVisible) throw new Exception("Tray operation did not finish in the background: "+expected);
    }

    internal static void CheckRunningService()
    {
        Exception? error=null;
        var thread=new Thread(()=>{
            try {
                var app=new Application { ShutdownMode=ShutdownMode.OnExplicitShutdown };
                app.Resources=new ResourceDictionary { Source=new Uri("/VakaVPN;component/Theme.xaml",UriKind.Relative) };
                var window=new MainWindow();
                if (((TextBlock)window.FindName("ConnectionStatus")).Text!="Подключён")
                    throw new Exception("A running prepared tunnel must appear connected before network checks");
                var pending = new TaskCompletionSource();
                var held = window.Run(() => pending.Task);
                ClickTrayAction(window,"Отключить VPN");
                WaitForTunnel(window,ServiceControllerStatus.Stopped);
                if (held.IsCompleted) throw new Exception("Stop must not wait for the busy panel operation");
                pending.SetResult();
                window.Dispatcher.Invoke(() => {}, DispatcherPriority.Background);
                if (!held.IsCompleted) throw new Exception("Test panel operation did not release");
                ClickTrayAction(window,"Подключить VPN");
                WaitForTunnel(window,ServiceControllerStatus.Running);
                Click((Button)window.FindName("ConnectionsDot"));
                var impulse = (Button)window.FindName("ImpulseAction");
                if (!impulse.IsEnabled || !Equals(impulse.Content, "Отключить VPN"))
                    throw new Exception("Connections page must allow local disconnect");
                Click(impulse);
                WaitForTunnel(window,ServiceControllerStatus.Stopped);
                ClickTrayAction(window,"Подключить VPN");
                WaitForTunnel(window,ServiceControllerStatus.Running);
                var blocker = new TaskCompletionSource();
                _ = window.Run(() => blocker.Task);
                bool closed = false;
                window.Closed += (_,_) => closed = true;
                ClickTrayAction(window,"Выйти из приложения");
                if (!closed) throw new Exception("Exit was blocked by panel work");
                blocker.SetResult();
                if (Amnezia.Status()!=ServiceControllerStatus.Running)
                    throw new Exception("Exiting the client from the tray stopped the tunnel");
                Amnezia.SwitchPrepared(false);
                var state=Vault.Read();
                Vault.Save(state with {AutoConnect=true, ResumeAfterUpdate=null});
                var updated=new MainWindow(background:true, afterUpdate:true);
                updated.Show();
                WaitForTunnel(updated,ServiceControllerStatus.Stopped);
                if (!Vault.Read().AutoConnect) throw new Exception("Update cleared auto-connect");
                updated.ExitClient();
                var background=new MainWindow(true);
                background.Show();
                WaitForTunnel(background,ServiceControllerStatus.Running);
                ClickTrayAction(background,"Настройки");
                if (!background.IsVisible || ((TextBlock)background.FindName("DetailTitle")).Text!="Настройки")
                    throw new Exception("Tray settings did not open the settings page");
                background.ExitClient();
                app.Shutdown();
            } catch(Exception ex){error=ex;}
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        if (!thread.Join(TimeSpan.FromSeconds(30))) throw new TimeoutException("Local tunnel state timed out");
        if(error!=null) throw new Exception("Initial tunnel display failed",error);
    }

    private static void Exercise(Identity paired)
    {
        var original = Vault.Read();
        if (original.Device != null || Amnezia.Status() != null) throw new Exception("Unexpected existing device");
        var device = VakaVPN.Panel.NewDevice("Test PC", original.Address);
        SynchronizationContext.SetSynchronizationContext(new DispatcherSynchronizationContext(Dispatcher.CurrentDispatcher));
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Resources = new ResourceDictionary { Source = new Uri("/VakaVPN;component/Theme.xaml", UriKind.Relative) };
        Vault.Save(original with { Device = device });
        try {
            CheckDeviceSelection();
            var window = new MainWindow();
            var menu=OpenTrayMenu(window);
            if(menu.Items.OfType<Forms.ToolStripMenuItem>().Single(i=>i.Text=="Подключить VPN").Enabled)
                throw new Exception("Tray must require a saved connection");
            menu.Close();
            var blocker = new TaskCompletionSource();
            var running = window.Run(() => blocker.Task);
            window.Show();
            var privateInstance = System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic;
            var catalog = typeof(MainWindow).GetField("workspace", privateInstance)!;
            var draw = typeof(MainWindow).GetMethod("Draw", privateInstance)!;
            var view = new VakaVPN.Panel.Workspace(null, null, null, [new VakaVPN.Panel.DeviceItem(1, "Рабочий ПК")],
                null, null, false, false);
            catalog.SetValue(window, view);
            draw.Invoke(window, null);
            if(!((Button)window.FindName("GuideSkip")).IsVisible)throw new Exception("Missing first-run invitation");
            Click((Button)window.FindName("GuideNext"));
            if(Vault.Read().GuideStep!=1)throw new Exception("Tutorial must start with navigation");
            Click((Button)window.FindName("GuideSkip"));
            if(Vault.Read().GuideStep!=-1 || ((FrameworkElement)window.FindName("GuideCard")).IsVisible)throw new Exception("Skip must be remembered");
            var confirmedProbe = NoticeDialog.ForProbe(window, "UPC", "Частичная доступность", true);
            var unconfirmedProbe = NoticeDialog.ForProbe(window, "UPC", "Проверка не подтверждена", false);
            if (!Equals(((Button)confirmedProbe.FindName("Confirm")).Content, "Подключиться") ||
                ((Button)confirmedProbe.FindName("Later")).Visibility != Visibility.Visible ||
                !Equals(((Button)unconfirmedProbe.FindName("Confirm")).Content, "Закрыть"))
                throw new Exception("Only a confirmed successful probe may offer to connect");
            var pause = NoticeDialog.PauseForProbe(window, "Запасной");
            if (!Equals(((Button)pause.FindName("Confirm")).Content, "Отключить и проверить") ||
                !((Button)pause.FindName("Later")).IsCancel)
                throw new Exception("Probe pause must require explicit consent");
            pause.Close();
            confirmedProbe.Close();
            unconfirmedProbe.Close();
            var choices = (StackPanel)window.FindName("WorkspaceOptions");
            var create = (Button)window.FindName("CreateDevice");
            if (choices.Children.Count != 1 || System.Windows.Automation.AutomationProperties.GetName(choices.Children[0]) != "Рабочий ПК" || create.IsVisible)
                throw new Exception("Device list does not reflect account quota");
            catalog.SetValue(window, view with { CanCreateDevice = true });
            draw.Invoke(window, null);
            if (!create.IsVisible) throw new Exception("Allowed device creation is missing");
            catalog.SetValue(window, view with { Device = 1, Devices = null,
                CanDeleteConnection = true, Connections = [new VakaVPN.Panel.ConnectionItem(3,"Офис","Active","1"), new VakaVPN.Panel.ConnectionItem(4,"Запасной","Active","1",Available:false,ProbeAvailable:true)] });
            draw.Invoke(window, null);
            if (System.Windows.Automation.AutomationProperties.GetName(choices.Children[0]) != "Офис")
                throw new Exception("Assigned connection missing from device");
            if (Equals(choices.Children[1].ReadLocalValue(UIElement.IsEnabledProperty), false) || !System.Windows.Automation.AutomationProperties.GetHelpText(choices.Children[1]).Contains("Возможны перебои"))
                throw new Exception("Network warning blocked selection or was missing");
            // The parent is deliberately disabled by blocker in this reset test.
            var row = (Button)choices.Children[1];
            var labels = (StackPanel)((DockPanel)((Border)row.Content).Child).Children[2];
            var probe = labels.Children.OfType<Button>().Single(b =>
                System.Windows.Automation.AutomationProperties.GetName(b) == "Проверить с этого устройства");
            if (!Equals(probe.ReadLocalValue(UIElement.IsEnabledProperty), true))
                throw new Exception("Unavailable network path cannot be tested");
            Click(choices.Children.OfType<Button>().Single(b => System.Windows.Automation.AutomationProperties.GetName(b) == "Удалить подключение"));
            if (!((StackPanel)window.FindName("DetailContent")).Children.OfType<Button>().Any(b => System.Windows.Automation.AutomationProperties.GetName(b) == "Запасной"))
                throw new Exception("Unavailable connection must still be removable");
            Click((Button)window.FindName("BackDetail"));

            var previousView = (VakaVPN.Panel.Workspace)catalog.GetValue(window)!;
            var afterDelete = VakaVPN.Panel.WithoutConnection(previousView with {Selected=4},4);
            if (afterDelete.Selected != null || afterDelete.Connections?.Single().Id != 3)
                throw new Exception("Acknowledged removal left stale workspace data");
            var country = new RouteParameter("country","Страна",[new ParameterValue("fr","🇫🇷 Франция","timeweb")]);
            catalog.SetValue(window, view with { Device = 1, Devices = null, CanCreateConnection = true, Routes = [new VakaVPN.Panel.RouteItem("fixed","Фиксированный VPN",[country])] });
            draw.Invoke(window, null);
            Click((Button)window.FindName("CreateProfile"));
            var submitNew=(Button)window.FindName("SubmitNew");
            if(submitNew.IsEnabled) throw new Exception("Route requires a country before creation");
            var routeRows=((StackPanel)window.FindName("AvailableRouteRows")).Children;
            Click(routeRows.OfType<WrapPanel>().Single().Children.OfType<Button>().Single());
            var providerMenu=routeRows.OfType<StackPanel>().Single(p=>Equals(p.Tag,"Провайдер"));
            Click(providerMenu.Children.OfType<StackPanel>().Single().Children.OfType<Button>().Single(b=>Equals(b.Content,"timeweb")));
            var filterCountry=routeRows.OfType<TextBox>().Single(b=>b.ToolTip?.ToString()=="Поиск · Страна");
            var france=routeRows.OfType<Button>().Single(b => System.Windows.Automation.AutomationProperties.GetName(b)=="🇫🇷 Франция");
            filterCountry.Text="нет совпадений";
            if(france.Visibility!=Visibility.Collapsed) throw new Exception("Route filter failed");
            filterCountry.Text="фран";
            if(france.Visibility!=Visibility.Visible) throw new Exception("Route search missed country");
            Click(france);
            if(!submitNew.IsEnabled) throw new Exception("Completed route cannot be created");
            Click((Button)window.FindName("BackDetail"));
            catalog.SetValue(window, null);
            draw.Invoke(window, null);
            var dispatcher = window.Dispatcher;
            var button = (Button)window.FindName("RestartPairing");

            bool confirm = false, shown = false;
            EventManager.RegisterClassHandler(typeof(BindingDialog), FrameworkElement.LoadedEvent,
                new RoutedEventHandler((sender, _) => {
                    var dialog = (BindingDialog)sender;
                    shown = true;
                    dialog.Dispatcher.BeginInvoke(() => {
                        if (confirm) Click((Button)dialog.FindName("ConfirmAction")); else dialog.Close();
                    });
                }));
            void Respond(bool accept) {
                confirm = accept;
                shown = false;
                Click(button);
                if (!shown) throw new Exception("Reset did not present a dialog");
            }
            var warning=new BindingDialog(window,"Русский VPN");
            if(warning.ShowDialog()==true || !((TextBlock)warning.FindName("Explanation")).Text.Contains("ненадолго"))
                throw new Exception("Cancelling a connection switch must return without confirmation");
            confirm=true;
            if(new BindingDialog(window,"Русский VPN").ShowDialog()!=true)throw new Exception("Switch action did not confirm");
            Respond(false);
            if (Vault.Read().Device?.Challenge != device.Challenge) throw new Exception("Cancellation cleared the device");
            Respond(true);
            blocker.SetResult();
            var setup = (FrameworkElement)window.FindName("Setup");
            if (window.FindName("DeviceName") != null) throw new Exception("Login asks for a device name");
            var frame = new DispatcherFrame();
            var deadline = DateTime.UtcNow.AddSeconds(5);
            var timer = new DispatcherTimer(TimeSpan.FromMilliseconds(20), DispatcherPriority.Background,
                (_, _) => {
                    if ((running.IsCompleted && setup.IsVisible) || DateTime.UtcNow >= deadline)
                        frame.Continue = false;
                }, dispatcher);
            Dispatcher.PushFrame(frame);
            timer.Stop();
            if (!running.IsCompletedSuccessfully || Vault.Read().Device != null || !setup.IsVisible)
                throw new Exception($"Reset incomplete: operation={running.Status}, pending={Vault.Read().Device != null}, setup={setup.Visibility}, message={((TextBlock)window.FindName("Message")).Text}", running.Exception);
            window.ExitClient();
            Vault.Save(original with { Device = paired });
            CheckDialLayout();
        }
        finally { Vault.Save(original); app.Shutdown(); }
    }
    private static void Click(Button b) => b.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));

    private static void CheckDeviceSelection()
    {
        var window = new MainWindow();
        try {
            var members = System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic;
            var view = new VakaVPN.Panel.Workspace(null, null, null, [new(7, "Телефон")], null, null, true, false);
            typeof(MainWindow).GetField("workspace", members)!.SetValue(window, view);
            typeof(MainWindow).GetMethod("Draw", members)!.Invoke(window, null);
            var acknowledge = new TaskCompletionSource();
            int posts = 0, reads = 0;
            window.WriteSelection = (_, _, _) => { posts++; return acknowledge.Task; };
            window.ReadDevice = (_, _) => ++reads == 1
                ? Task.FromException<VakaVPN.Panel.Workspace?>(new System.IO.IOException("Read timed out"))
                : Task.FromResult<VakaVPN.Panel.Workspace?>(view with {Device=7, Name="Телефон", Devices=null, Connections=[]});
            var rows = (StackPanel)window.FindName("WorkspaceOptions");
            Click((Button)rows.Children[0]);
            var spinner = (ProgressBar)window.FindName("DeviceSpinner");
            var status = (TextBlock)window.FindName("DeviceStatus");
            if (!spinner.IsIndeterminate || !status.Text.Contains("Телефон") || posts!=1)
                throw new Exception("Device selection needs immediate progress");
            acknowledge.SetResult();
            window.Dispatcher.Invoke(() => {}, DispatcherPriority.ApplicationIdle);
            var retry = (Button)window.FindName("RetryDevice");
            if (retry.Visibility != Visibility.Visible || !status.Text.Contains("Устройство выбрано"))
                throw new Exception("Confirmed selection must expose read-only retry");
            Click(retry);
            if (((TextBlock)window.FindName("WorkspaceTitle")).Text != "Подключения" || reads!=2 || posts!=1)
                throw new Exception("Retry must open connections without another device mutation");
            var ready = view with { Device=7, Devices=null, Connections=[new(9,"Личное","Active","1"), new(10,"Запасное","Active","1")] };
            typeof(MainWindow).GetField("workspace", members)!.SetValue(window, ready);
            typeof(MainWindow).GetMethod("Draw", members)!.Invoke(window, null);
            var saving = new TaskCompletionSource();
            window.WriteSelection = (_, path, _) => path == "connection" ? saving.Task : throw new Exception(path);
            Click((Button)rows.Children[0]);
            if (((FrameworkElement)window.FindName("ImpulseCard")).Visibility!=Visibility.Visible ||
                ((TextBlock)window.FindName("ImpulseTitle")).Text!="Личное")
                throw new Exception("Connection diagram must follow the pending selection");
            if (!spinner.IsIndeterminate || ((StackPanel)window.FindName("WorkspaceActions")).Visibility != Visibility.Visible || ((Button)window.FindName("CancelSelection")).Visibility != Visibility.Visible)
                throw new Exception("Connection picker must immediately show the pending connection");
            if (rows.Children[0] is not Border { Background: LinearGradientBrush, Child: DockPanel pending }
                || pending.Children[1] is not Button { Content: "Отменить", IsEnabled: true }
                || rows.Children[1].IsEnabled || (double)rows.Children[1].GetAnimationBaseValue(UIElement.OpacityProperty) >= .5)
                throw new Exception("Only the target must glow, with an enabled inline cancel action");
            saving.SetException(new System.IO.IOException("Выбор отклонён"));
            window.Dispatcher.Invoke(() => {}, DispatcherPriority.ApplicationIdle);
            if (((TextBlock)window.FindName("Message")).Text != "Выбор отклонён" || spinner.IsIndeterminate)
                throw new Exception("A rejected selection must restore the picker and explain the error");
            if (rows.Children[0] is not Button || !rows.Children[1].IsEnabled ||
                (double)rows.Children[1].GetAnimationBaseValue(UIElement.OpacityProperty) != 1)
                throw new Exception("Failure must remove pending highlighting and restore the other rows");
            saving = new TaskCompletionSource();
            Click((Button)rows.Children[0]);
            Click((Button)((DockPanel)((Border)rows.Children[0]).Child).Children[1]);
            saving.SetResult();
            window.Dispatcher.Invoke(() => {}, DispatcherPriority.ApplicationIdle);
            if (rows.Children[0] is not Button || spinner.IsIndeterminate || !rows.Children[1].IsEnabled)
                throw new Exception("Cancel must restore the connection list");
        }
        finally { window.ExitClient(); }
    }

    private static void CheckDialLayout()
    {
        var window = new MainWindow();
        var pending = new TaskCompletionSource();
        window.QueryRelease = () => Task.FromResult<(Version,Release?)>((new Version(0,1,39,0),null));
        _ = window.Run(() => pending.Task);
        try {
            window.Show();
            var members = System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic;
            var health = typeof(MainWindow).GetField("health", members)!;
            var draw = typeof(MainWindow).GetMethod("Draw", members)!;
            health.SetValue(window, "down"); draw.Invoke(window, null);
            window.UpdateLayout();
            var warning = (Expander)window.FindName("Warning");
            var orbit = (OrbitDial)window.FindName("Orbit");
            var diagram = (FrameworkElement)window.FindName("ImpulseCard");
            var renderNetwork = typeof(MainWindow).GetMethod("RenderNetwork", members)!;
            var networkTitle = (TextBlock)window.FindName("NetworkTitle");
            renderNetwork.Invoke(window, [true, false]);
            if (!networkTitle.IsVisible || networkTitle.Text != "Нет интернета даже без VPN" || !orbit.Action.IsEnabled)
                throw new Exception("Offline warning should keep the dial available");
            renderNetwork.Invoke(window, [false, true]);
            if (!Equals(((Button)window.FindName("NetworkCheck")).Content, "Проверить без VPN"))
                throw new Exception("Tunnel outage needs a separate manual check");
            renderNetwork.Invoke(window, [false, false]);
            if (networkTitle.IsVisible) throw new Exception("Stale network warning");
            if (diagram.IsVisible) throw new Exception("The VPN dial page must not show a route animation");
            if (!warning.IsVisible || warning.IsExpanded || warning.ActualHeight > 48 || !orbit.IsVisible || !orbit.Action.IsEnabled)
                throw new Exception("Offline panel must leave the saved VPN accessible below a compact status");
            health.SetValue(window, "up"); draw.Invoke(window, null);
            if (((FrameworkElement)window.FindName("CatalogCard")).IsVisible)
                throw new Exception("Home should show only the current route");
            window.Hide();
            ClickTrayAction(window,"Открыть VakaVPN");
            if (!window.IsVisible) throw new Exception("Tray did not restore the window");
            window.Width=1200;window.Height=800;window.UpdateLayout();
            var content=(FrameworkElement)window.FindName("BodyScroll");
            var left=content.TranslatePoint(new Point(),window).X;
            if(content.ActualWidth>540 || Math.Abs((window.ActualWidth-content.ActualWidth)/2-left)>20)
                throw new Exception("Wide windows must centre the app content");
            var wheel=new System.Windows.Input.MouseWheelEventArgs(System.Windows.Input.Mouse.PrimaryDevice,Environment.TickCount,120)
                {RoutedEvent=System.Windows.Input.Mouse.PreviewMouseWheelEvent};
            content.RaiseEvent(wheel);
            if(!diagram.IsVisible) throw new Exception("The connections page must show the current route");
            if(!wheel.Handled || !Equals(((Button)window.FindName("ConnectionsDot")).Content,"●"))
                throw new Exception("Scrolling up must move right to connections");
            Click((Button)window.FindName("HomeDot"));
            window.Width=462;window.Height=558;window.UpdateLayout();
            Click((Button)window.FindName("ServicesDot"));
            if (!((FrameworkElement)window.FindName("ServicesPage")).IsVisible) throw new Exception("Service checks must be the third page");
            Click((Button)window.FindName("HomeDot"));
            Click((Button)window.FindName("RouteDetails"));
            if(((StackPanel)window.FindName("DetailContent")).Children.OfType<Button>().Any(b=>System.Windows.Automation.AutomationProperties.GetName(b)=="Маршрут"))
                throw new Exception("Connection details must not show a route card");
            window.OpenRouteCatalog();
            if (((ItemsControl)window.FindName("PresetOptions")).Items.Count != 1
                || !((FrameworkElement)window.FindName("CatalogBody")).IsVisible
                || !((Button)window.FindName("CatalogRefresh")).IsVisible)
                throw new Exception("Route page must show the signed catalog and refresh");
            var search = (TextBox)window.FindName("PresetSearch");
            var list = (ItemsControl)window.FindName("PresetOptions");
            search.Text = "unknown";
            if (list.Items.Count != 0) throw new Exception("Search retained an unmatched preset");
            search.Text = "nl";
            if (list.Items.Count != 1) throw new Exception("Search did not match a route hop");
            search.Clear();
            Click((Button)window.FindName("HomeDot"));
            foreach (var width in new[] { 380, 360, 820 }) {
                window.Width = width;
                window.UpdateLayout();
                var dial = (OrbitDial)window.FindName("Orbit");
                var bounds = dial.Action.TransformToAncestor(dial).TransformBounds(new Rect(dial.Action.RenderSize));
                if (!dial.IsVisible || bounds.Width < 185 || Math.Abs(bounds.Width - bounds.Height) > 1
                    || !new Rect(dial.RenderSize).Contains(bounds))
                    throw new Exception($"VPN button size at window width {width}: {bounds}");
                if (((Image)window.FindName("Brand")).Source is not DrawingImage)
                    throw new Exception("The header logo must stay vector at every DPI.");
            }
            Click((Button)window.FindName("RouteDetails"));
            if (((TextBlock)window.FindName("DetailTitle")).Text != "Текущее подключение" ||
                !((StackPanel)window.FindName("DetailContent")).Children.OfType<Border>().Select(b=>b.Child).OfType<Grid>()
                    .SelectMany(g=>g.Children.OfType<TextBlock>()).Any(t=>t.Text=="Получено / отправлено"))
                throw new Exception("Route details must show live traffic totals");
            Click(((StackPanel)window.FindName("DetailContent")).Children.OfType<Button>().First());
            if (!Equals(typeof(MainWindow).GetField("page",members)!.GetValue(window),1))
                throw new Exception("Connection details must open connections");
            var failureDialog = new NoticeDialog(window,"Не удалось подключиться","Ошибка",true,true);
            if(!Equals(((Button)failureDialog.FindName("Confirm")).Content,"Выбрать другое подключение"))
                throw new Exception("Offer a different connection after failure");
            failureDialog.Close();
            Click((Button)window.FindName("BrandHome"));
            if(!((OrbitDial)window.FindName("Orbit")).IsVisible || ((FrameworkElement)window.FindName("Settings")).IsVisible)
                throw new Exception("Brand must return to the VPN page");
            Click((Button)window.FindName("Gear"));
            if(((TextBlock)window.FindName("DetailTitle")).Text!="Настройки" ||
                !((StackPanel)window.FindName("DetailContent")).Children.OfType<Button>().Any(b => System.Windows.Automation.AutomationProperties.GetName(b) == "Выйти из аккаунта"))
                throw new Exception("Missing settings section");
            var sections=(StackPanel)window.FindName("DetailContent");
            Click(sections.Children.OfType<Button>().Single(b =>
                System.Windows.Automation.AutomationProperties.GetName(b) == "Обновления"));
            typeof(MainWindow).GetField("checkedVersion", members)!.SetValue(window, new Version(0,1,39,0));
            typeof(MainWindow).GetMethod("RefreshVersion", members)!.Invoke(window, null);
            var versionRow = (Grid)((Border)sections.Children[1]).Child;
            if (((TextBlock)versionRow.Children[0]).Text != "Последняя доступная версия" ||
                ((TextBlock)versionRow.Children[1]).Text != "0.1.39")
                throw new Exception("Missing checked version when panel hint is absent");
            var check = (Button)window.FindName("VersionAction");
            var install = (Button)window.FindName("InstallUpdateButton");
            foreach (var (patch, expected) in new[] {(42,42), (43,43), (42,43)}) {
                string tag = "0.1." + patch;
                var release = new Release(new WindowsAsset("VakaVPN-Windows-x64",tag,Updates.AssetName,1,""),
                    new UpdateProof("",""),new Uri("https://github.com/test"));
                window.QueryRelease = () => Task.FromResult<(Version,Release?)>((new Version(0,1,patch,0),release));
                Click(check);
                if (!check.IsEnabled || !Equals(check.Content,"Проверить обновления") ||
                        !install.IsVisible || !Equals(install.Content,"Установить VakaVPN 0.1." + expected))
                    throw new Exception("Checking for newer builds must remain available alongside installation.");
            }
            if (((TextBlock)versionRow.Children[1]).Text != "0.1.43")
                throw new Exception("Stale metadata replaced the newest release.");
            Click((Button)window.FindName("BackDetail"));
            Click((Button)sections.Children[5]);
            var launch=(CheckBox)sections.Children[0];
            var minimized=(CheckBox)sections.Children[1];
            if(minimized.Content?.ToString()!="Запускать свёрнутым" || minimized.IsEnabled!=(launch.IsChecked==true) || minimized.IsChecked==true)
                throw new Exception("Start minimized must be opt-in and depend on autostart");
            var motion=sections.Children.OfType<CheckBox>().Single(b=>Equals(b.Content,"Анимация подключения"));
            if(motion.IsChecked!=true) throw new Exception("Connection animation should default to on");
            motion.IsChecked=false;
            motion.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            if(!Vault.Read().DisableImpulse) throw new Exception("Animation setting did not persist");
            motion.IsChecked=true;
            motion.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            var autoVpn=(CheckBox)sections.Children[2];
            if (launch.Content?.ToString()!="Запускать при входе в Windows" || autoVpn.Content?.ToString()!="Подключать последний VPN при запуске")
                throw new Exception("Startup preferences missing");
            autoVpn.IsChecked=true;
            autoVpn.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            if(!Vault.Read().AutoConnect) throw new Exception("Auto-connect preference was not saved");
            Click((Button)window.FindName("BackDetail"));
            ClientJournal.Record("API · GET /api/portal/mobile/profile · HTTP 503 · ID journal-check · 34 мс");
            Click((Button)sections.Children[2]);
            window.UpdateLayout();
            var journal = (JournalView)sections.Children[0];
            ((TextBox)journal.FindName("Search")).Text = "journal-check";
            var events = (ListBox)journal.FindName("Events");
            if (events.Items.Count == 0 || events.Items[0] is not JournalEntry entry ||
                entry.Stamp.Contains("T") && entry.Stamp.Contains("Z") || entry.Status != "HTTP 503" ||
                entry.Duration != "34 мс" || !entry.Error)
                throw new Exception("Journal must expose a searchable, locally formatted API error");
            Click((Button)window.FindName("BackDetail"));
            Click((Button)sections.Children[0]);
            window.UpdateLayout();
            var editor=(TrafficDialog)sections.Children[0];
            if(!((TextBox)editor.FindName("Entries")).IsVisible || !((TextBox)editor.FindName("VpnEntries")).IsVisible)
                throw new Exception("Both traffic directions must be visible while editing a draft");
            Click((Button)editor.FindName("ProfilePicker"));
            if(!((StackPanel)editor.FindName("Library")).IsVisible)throw new Exception("Template library did not open");
            var library=(StackPanel)editor.FindName("Library");
            Click(library.Children.OfType<Button>().Single());
            if(!((TextBox)editor.FindName("TemplateName")).IsVisible)throw new Exception("Local template form did not open");
            Click((Button)window.FindName("BackDetail"));Click((Button)window.FindName("BackDetail"));
            Click((Button)window.FindName("BackDetail"));
            Click((Button)window.FindName("Gear"));
            window.OpenRouteCatalog();
            _ = window.RequestRoute(new Preset("nl","Нидерланды",["RU","NL"],"3.1",false));
            window.OpenRouteCatalog();
            var cancel = (Button)window.FindName("CancelPreset");
            if (!cancel.IsVisible || !cancel.IsEnabled || !list.IsEnabled)
                throw new Exception("Route choice and cancellation must remain available during switching");
            cancel.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            if (cancel.IsEnabled || !list.IsEnabled) throw new Exception("A new route must be selectable while undoing");
            bool queried = false;
            window.QueryRelease = () => {
                queried = true;
                return Task.FromResult<(Version,Release?)>((new Version(0,1,43,0),null));
            };
            Click((Button)window.FindName("HomeRefresh"));
            if (!queried) throw new Exception("Home refresh must check for releases even during a route change");
        } finally { pending.SetResult(); window.ExitClient(); }
    }

}
