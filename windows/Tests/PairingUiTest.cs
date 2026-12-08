using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using VakaVPN;

internal static class PairingUiTest
{
    internal static void Run()
    {
        if (Environment.GetEnvironmentVariable("GITHUB_ACTIONS") != "true")
            throw new InvalidOperationException("Run the pairing UI test in a disposable Actions job.");
        Exception? error = null;
        var thread = new Thread(() => {
            try { Exercise(); } catch (Exception e) { error = e; }
        }) { IsBackground = true };
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        if (!thread.Join(TimeSpan.FromSeconds(30))) throw new TimeoutException("Reset dialog did not complete.");
        if (error != null) throw new Exception("Reset UI regression", error);
    }

    private static void Exercise()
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
            var dispatcher = window.Dispatcher;
            var button = (Button)window.FindName("RestartPairing");
            void Click(Button b) => b.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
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
            Respond(false);
            if (Vault.Read().Device?.Challenge != device.Challenge) throw new Exception("Cancellation cleared the device");
            Respond(true);
            blocker.SetResult();
            var setup = (FrameworkElement)window.FindName("Setup");
            var name = (TextBox)window.FindName("DeviceName");
            var frame = new DispatcherFrame();
            var deadline = DateTime.UtcNow.AddSeconds(5);
            var timer = new DispatcherTimer(TimeSpan.FromMilliseconds(20), DispatcherPriority.Background,
                (_, _) => {
                    if ((running.IsCompleted && setup.IsVisible && name.Text == device.Name) || DateTime.UtcNow >= deadline)
                        frame.Continue = false;
                }, dispatcher);
            Dispatcher.PushFrame(frame);
            timer.Stop();
            if (!running.IsCompletedSuccessfully || Vault.Read().Device != null || !setup.IsVisible || name.Text != device.Name)
                throw new Exception($"Reset incomplete: operation={running.Status}, pending={Vault.Read().Device != null}, setup={setup.Visibility}, prefilled={name.Text == device.Name}, message={((TextBlock)window.FindName("Message")).Text}", running.Exception);
            window.Close();
        }
        finally { Vault.Save(original); app.Shutdown(); }
    }
}
