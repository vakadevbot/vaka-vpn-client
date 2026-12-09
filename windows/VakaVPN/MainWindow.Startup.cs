using System.ComponentModel;
using System.ServiceProcess;
using System.Windows;
using System.Windows.Controls;
using Forms = System.Windows.Forms;
using Microsoft.Win32;

namespace VakaVPN;

public partial class MainWindow
{
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private bool started, exiting, restoringSession;
    private static string StartupCommand => $"\"{Environment.ProcessPath}\" --background";

    private void ConfigureTray(bool background)
    {
        if (background) { ShowActivated=false; ShowInTaskbar=false; Opacity=0; }
        // Portable clients can be moved. Refresh only an existing opt-in registration.
        try {
            using var run=Registry.CurrentUser.OpenSubKey(RunKey,writable:true);
            if (run?.GetValue("VakaVPN") is string previous && !previous.Equals(StartupCommand,StringComparison.OrdinalIgnoreCase))
                run.SetValue("VakaVPN",StartupCommand);
        } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException) {
            ClientJournal.Record("Windows · Не удалось обновить путь автозапуска");
        }
        var menu = CreateTrayMenu();
        tray.ContextMenuStrip = menu;
        Closed += (_, _) => menu.Dispose();
        tray.Visible=true;
        tray.MouseClick += (_, e) => { if (e.Button==Forms.MouseButtons.Left) RestoreFromTray(); };
        StateChanged += (_, _) => { if (WindowState==WindowState.Minimized) Hide(); };
        Closing += (_, e) => {
            if (exiting || Dispatcher.HasShutdownStarted) return;
            e.Cancel=true;
            Dispatcher.BeginInvoke(new Action(Hide));
        };
        Application.Current.SessionEnding += SessionEnding;
        Closed += (_, _) => Application.Current.SessionEnding -= SessionEnding;
    }

    private void SessionEnding(object sender, System.Windows.SessionEndingCancelEventArgs e) => exiting=true;

    internal void ExitClient()
    {
        exiting=true;
        Close();
    }

    private bool SessionMatches(Profile current) =>
        state.Session is {} s && s.Binding==current.Challenge && s.Connection==current.Connection;

    private void RestoreSession()
    {
        if (profile == null) return;
        var status=Amnezia.Status();
        desiredInitialized=true;
        targetOn=Amnezia.IsActive(status);
        restoringSession=status==ServiceControllerStatus.Running && Amnezia.PreparedEntryIndex(profile)!=null;
        if ((!restoringSession || !SessionMatches(profile)) && state.Session!=null)
            Save(state with {Session=null});
    }

    private async Task StartSavedTunnel()
    {
        bool resume=state.ResumeAfterUpdate is {} old && old!=typeof(MainWindow).Assembly.GetName().Version!.ToString(3);
        if (profile==null || !(resume || state.AutoConnect)) return;
        try {
            if (!Amnezia.IsActive(Amnezia.Status())) {
                int entry=Amnezia.PreparedEntryIndex(profile) ?? selectedEntryIndex;
                await Run(async () => {
                    changingTunnel=true;
                    try {
                        TunnelIntent(true); Draw();
                        await Task.Run(()=>Amnezia.Request("--connect",entry));
                    } catch { TunnelIntent(false); throw; }
                    finally { changingTunnel=false; }
                }, wait:true);
            }
            if (resume && Amnezia.IsActive(Amnezia.Status())) Save(state with {ResumeAfterUpdate=null});
        } catch (Exception ex) when (ex is IOException or InvalidOperationException or Win32Exception) {
            Message.Text="Не удалось автоматически подключить VPN.";
        }
    }

    private void StartupSettings()
    {
        ShowDetail("startup","Автозапуск");
        var launch = new CheckBox { Content="Запускать при входе в Windows", Style=(Style)FindResource("OrbitSwitch") };
        using (var key=Registry.CurrentUser.OpenSubKey(RunKey))
            launch.IsChecked=key?.GetValue("VakaVPN") is string;
        launch.Click += (_, _) => {
            bool enabled=launch.IsChecked==true;
            try {
                using var key=Registry.CurrentUser.CreateSubKey(RunKey);
                if (enabled) key.SetValue("VakaVPN",StartupCommand);
                else key.DeleteValue("VakaVPN",false);
            } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException) {
                launch.IsChecked=!enabled;
                Message.Text="Windows не сохранила настройку автозапуска.";
            }
        };
        DetailContent.Children.Add(launch);
        var connect=new CheckBox { Content="Подключать последний VPN при запуске", IsChecked=state.AutoConnect, Style=(Style)FindResource("OrbitSwitch") };
        connect.Click += (_, _) => Save(state with {AutoConnect=connect.IsChecked==true});
        DetailContent.Children.Add(connect);
        var exit=new Button { Content="Завершить работу приложения" };
        exit.Click += (_, _) => ExitClient();
        DetailContent.Children.Add(exit);
    }
}
