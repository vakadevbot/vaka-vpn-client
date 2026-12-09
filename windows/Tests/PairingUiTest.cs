using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using VakaVPN;

internal static class PairingUiTest
{
    internal static void Run(Identity paired)
    {
        if (Environment.GetEnvironmentVariable("GITHUB_ACTIONS") != "true")
            throw new InvalidOperationException("Run the pairing UI test in a disposable Actions job.");
        Exception? error = null;
        var thread = new Thread(() => {
            try { Exercise(paired); } catch (Exception e) { error = e; }
        }) { IsBackground = true };
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        if (!thread.Join(TimeSpan.FromSeconds(30))) throw new TimeoutException("Reset dialog did not complete.");
        if (error != null) throw new Exception("Reset UI regression", error);
    }

    private static void Exercise(Identity paired)
    {
        var original = Vault.Read();
        if (original.Device != null || Amnezia.Status() != null) throw new Exception("Unexpected existing device");
        var device = VakaVPN.Panel.NewDevice("Test PC", original.Address);
        SynchronizationContext.SetSynchronizationContext(new DispatcherSynchronizationContext(Dispatcher.CurrentDispatcher));
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Resources = new ResourceDictionary { Source = new Uri("/VakaVPN;component/Theme.xaml", UriKind.Relative) };
        Vault.Save(original with { Device = device, AutoInstall = false });
        try {
            var window = new MainWindow();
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
            var choices = (StackPanel)window.FindName("WorkspaceOptions");
            var create = (Button)window.FindName("CreateDevice");
            if (choices.Children.Count != 1 || System.Windows.Automation.AutomationProperties.GetName(choices.Children[0]) != "Рабочий ПК" || create.IsVisible)
                throw new Exception("Device list does not reflect account quota");
            catalog.SetValue(window, view with { CanCreateDevice = true });
            draw.Invoke(window, null);
            if (!create.IsVisible) throw new Exception("Allowed device creation is missing");
            catalog.SetValue(window, view with { Device = 1, Devices = null,
                Connections = [new VakaVPN.Panel.ConnectionItem(3,"Офис","Active","1")] });
            draw.Invoke(window, null);
            if (System.Windows.Automation.AutomationProperties.GetName(choices.Children[0]) != "Офис")
                throw new Exception("Assigned connection missing from device");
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
            window.Close();
            Vault.Save(original with { Device = paired, AutoInstall = false });
            CheckDialLayout();
        }
        finally { Vault.Save(original); app.Shutdown(); }
    }
    private static void Click(Button b) => b.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));

    private static void CheckDialLayout()
    {
        var window = new MainWindow();
        var pending = new TaskCompletionSource();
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
            if (!warning.IsVisible || warning.IsExpanded || warning.ActualHeight > 48 || !orbit.IsVisible || !orbit.Action.IsEnabled)
                throw new Exception("Offline panel must leave the saved VPN accessible below a compact status");
            void Capture(string name) {
                var frame=new DispatcherFrame();
                var timer=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(350)};
                timer.Tick+=(_,_)=>{timer.Stop();frame.Continue=false;};timer.Start();Dispatcher.PushFrame(frame);
                window.UpdateLayout();
                var root=(FrameworkElement)window.Content;
                ((Grid)root).Background=window.Background;
                var width=(int)Math.Ceiling(root.ActualWidth+36);var height=(int)Math.Ceiling(root.ActualHeight+20);
                var img=new RenderTargetBitmap(width,height,96,96,PixelFormats.Pbgra32);
                var visual=new DrawingVisual();
                using(var ctx=visual.RenderOpen()){
                    ctx.DrawRectangle(window.Background,null,new Rect(0,0,width,height));
                    ctx.DrawRectangle(new VisualBrush(root){Stretch=Stretch.Fill},null,new Rect(18,12,root.ActualWidth,root.ActualHeight));
                }
                img.Render(visual);
                var encoder=new PngBitmapEncoder();encoder.Frames.Add(BitmapFrame.Create(img));
                Directory.CreateDirectory("orbita-native");
                using var f=File.Create("orbita-native/"+name+".png"); encoder.Save(f);
            }
            health.SetValue(window, "up"); draw.Invoke(window, null);
            var profileField=typeof(MainWindow).GetField("profile",members)!;
            var stored=(Profile)profileField.GetValue(window)!;
            var busyField=typeof(MainWindow).GetField("busy",members)!;
            profileField.SetValue(window,stored with {Config=stored.Config.Replace("127.0.0.1:51892","192.0.2.24:51820"),Presets=[new("eu","Европа",["TW RU","CNT EU"],"3.1",true),new("nl","Нидерланды",["TW RU","TW NL"],"3.1",false)], Relays=[]});
            busyField.SetValue(window,false);
            draw.Invoke(window,null);
            var warningPreview=new BindingDialog(window,"Русский VPN");
            var presentation=(FrameworkElement)warningPreview.Content;
            presentation.Measure(new Size(370,1000));presentation.Arrange(new Rect(0,0,370,presentation.DesiredSize.Height));
            var bitmap=new RenderTargetBitmap(370,(int)Math.Ceiling(presentation.ActualHeight),96,96,PixelFormats.Pbgra32);
            bitmap.Render(presentation);var png=new PngBitmapEncoder();png.Frames.Add(BitmapFrame.Create(bitmap));
            Directory.CreateDirectory("orbita-native");using(var file=File.Create("orbita-native/windows-confirm.png"))png.Save(file);
            var demoRules=new TrafficPolicy("Повседневный",Split:true,Sites:["*.ru"],VpnSites:["github.com"],WindowsApps:["firefox.exe"],AndroidApps:["org.mozilla.firefox"]);
            profileField.SetValue(window,((Profile)profileField.GetValue(window)!) with{TrafficPresets=[demoRules]});
            void OpenSection(int n){Click((Button)window.FindName("Gear"));Click((Button)((StackPanel)window.FindName("DetailContent")).Children[n]);}
            OpenSection(0);
            var traffic=(TrafficDialog)((StackPanel)window.FindName("DetailContent")).Children[0];
            Click((Button)traffic.FindName("ProfilePicker"));
            var templates=(StackPanel)traffic.FindName("Profiles");
            Click(templates.Children.OfType<Button>().First());
            var preview=(StackPanel)traffic.FindName("Preview");
            Click(preview.Children.OfType<Button>().First());
            Capture("windows-traffic");Click((Button)traffic.FindName("AppsButton"));Capture("windows-apps");
            Click((Button)traffic.FindName("ProfilePicker"));Capture("windows-templates");
            Click(templates.Children.OfType<Button>().First());Capture("windows-preview");Click((Button)window.FindName("BackDetail"));
            Click(((StackPanel)traffic.FindName("Library")).Children.OfType<Button>().Single());Capture("windows-naming");
            Click((Button)window.FindName("Gear"));OpenSection(1);Capture("windows-kill");Click((Button)window.FindName("Gear"));
            OpenSection(3);Capture("windows-updates");Click((Button)window.FindName("Gear"));OpenSection(4);Capture("windows-backend");Click((Button)window.FindName("Gear"));
            ClientJournal.Record("API · GET /api/portal/mobile/profile · HTTP 200 · ID demo-7f28a1 · 124 мс");
            OpenSection(2);Capture("windows-journal");
            var logRows=(StackPanel)((StackPanel)window.FindName("DetailContent")).Children[2];Click((Button)logRows.Children[0]);
            Capture("windows-event");Click((Button)window.FindName("Gear"));
            busyField.SetValue(window,true);profileField.SetValue(window,stored);draw.Invoke(window,null);
            if (((FrameworkElement)window.FindName("CatalogCard")).IsVisible)
                throw new Exception("Home should show only the current route");
            Click((Button)window.FindName("RoutesDot"));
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
            if (((TextBlock)window.FindName("DetailTitle")).Text != "Текущий маршрут" ||
                ((System.Windows.Controls.Panel)window.FindName("DetailContent")).Children.Count!=5)
                throw new Exception("Route details must show the route and four data rows");
            Click((Button)window.FindName("BackDetail"));
            Click((Button)window.FindName("Gear"));
            if(((TextBlock)window.FindName("DetailTitle")).Text!="Настройки" ||
                ((System.Windows.Controls.Panel)window.FindName("DetailContent")).Children.Count!=5)
                throw new Exception("Settings must open the five-section menu");
            var sections=(StackPanel)window.FindName("DetailContent");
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
            Click((Button)window.FindName("RoutesDot"));
            _ = window.RequestRoute(new Preset("nl","Нидерланды",["RU","NL"],"3.1",false));
            Click((Button)window.FindName("RoutesDot"));
            var cancel = (Button)window.FindName("CancelPreset");
            if (!cancel.IsVisible || !cancel.IsEnabled || !list.IsEnabled)
                throw new Exception("Route choice and cancellation must remain available during switching");
            cancel.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            if (cancel.IsEnabled || !list.IsEnabled) throw new Exception("A new route must be selectable while undoing");
        } finally { pending.SetResult(); window.Close(); }
    }

}
