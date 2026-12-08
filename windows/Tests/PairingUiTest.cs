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
        var app = new App();
        app.InitializeComponent();
        app.ShutdownMode = ShutdownMode.OnExplicitShutdown;
        Vault.Save(original with { Device = device, AutoInstall = false });
        try {
            var window = new MainWindow();
            var blocker = new TaskCompletionSource();
            var running = window.Run(() => blocker.Task);
            window.Show();
            var dispatcher = window.Dispatcher;
            var button = (Button)window.FindName("RestartPairing");
            void Click(Button b) => b.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            void Respond(bool confirm) {
                dispatcher.BeginInvoke(() => {
                    var dialog = app.Windows.OfType<BindingDialog>().Single();
                    if (confirm) Click((Button)dialog.FindName("ConfirmAction")); else dialog.Close();
                });
                Click(button);
            }
            Respond(false);
            if (Vault.Read().Device?.Challenge != device.Challenge) throw new Exception("Cancellation cleared the device");
            Respond(true);
            blocker.SetResult();
            var frame = new DispatcherFrame();
            dispatcher.BeginInvoke(DispatcherPriority.ApplicationIdle, () => frame.Continue = false);
            Dispatcher.PushFrame(frame);
            running.GetAwaiter().GetResult();
            if (Vault.Read().Device != null || !((FrameworkElement)window.FindName("Setup")).IsVisible ||
                ((TextBox)window.FindName("DeviceName")).Text != device.Name)
                throw new Exception("Confirmed reset during an operation did not return to setup");
            window.Close();
        }
        finally { Vault.Save(original); app.Shutdown(); }
    }
}
