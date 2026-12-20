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
    private string StartupCommand => CommandForStartup(state.StartMinimized);
    internal static string CommandForStartup(bool minimized) => $"\"{Environment.ProcessPath}\"" + (minimized ? " --background" : "");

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
        if (exiting) return;
        exiting=true;
        polling?.Cancel();
        // Owned dialogs and background work must not keep the tray application alive.
        Close();
        if (Application.Current is App app && !Dispatcher.HasShutdownStarted) app.Shutdown();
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

    private static string CurrentVersion => typeof(MainWindow).Assembly.GetName().Version!.ToString(3);

    internal static string? ResumeMarker(bool stopping, ServiceControllerStatus? status) =>
        !stopping && status is (ServiceControllerStatus.Running or ServiceControllerStatus.StartPending)
            ? CurrentVersion : null;

    // Only the updater's immediate relaunch restores the pre-update state.
    internal static bool ShouldConnectOnLaunch(bool afterUpdate, bool autoConnect, string? resumeFrom) =>
        afterUpdate ? resumeFrom is not null && resumeFrom != CurrentVersion : autoConnect;

    private async Task StartSavedTunnel(bool afterUpdate)
    {
        if (profile==null || !ShouldConnectOnLaunch(afterUpdate, state.AutoConnect, state.ResumeAfterUpdate)) return;
        try {
            if (!Amnezia.IsActive(Amnezia.Status())) {
                int entry=Amnezia.PreparedEntryIndex(profile) ?? selectedEntryIndex;
                await Run(async () => {
                    if (manualOff || exiting) return;
                    changingTunnel=true;
                    try {
                        TunnelIntent(true); Draw();
                        await StartServiceIfWanted(()=>Amnezia.Request("--connect",entry));
                    } catch { TunnelIntent(false); throw; }
                    finally { changingTunnel=false; }
                }, wait:true);
            }
            if (state.ResumeAfterUpdate!=null && Amnezia.IsActive(Amnezia.Status())) Save(state with {ResumeAfterUpdate=null});
        } catch (Exception ex) when (ex is IOException or InvalidOperationException or Win32Exception) {
            Message.Text="Не удалось автоматически подключить VPN.";
        }
    }

    private void StartupSettings()
    {
        if(state.GuideStep==4)SetGuide(5);
        ShowDetail("startup","Автозапуск");
        var launch = new CheckBox { Content="Запускать при входе в Windows", Style=(Style)FindResource("OrbitSwitch") };
        using (var key=Registry.CurrentUser.OpenSubKey(RunKey))
            launch.IsChecked=key?.GetValue("VakaVPN") is string;
        var minimized=new CheckBox { Content="Запускать свёрнутым",IsChecked=state.StartMinimized,IsEnabled=launch.IsChecked==true,Style=(Style)FindResource("OrbitSwitch") };
        minimized.Click+=(_,_)=>{
            bool before=state.StartMinimized;
            try {
                using var key=Registry.CurrentUser.CreateSubKey(RunKey);
                if(key.GetValue("VakaVPN") is string)key.SetValue("VakaVPN",CommandForStartup(minimized.IsChecked==true));
                Save(state with { StartMinimized=minimized.IsChecked==true });
            } catch(Exception ex) when(ex is IOException or UnauthorizedAccessException or System.Security.SecurityException) {
                minimized.IsChecked=before;Message.Text="Windows не сохранила настройку запуска.";
            }
        };
        launch.Click += (_, _) => {
            bool enabled=launch.IsChecked==true;
            try {
                using var key=Registry.CurrentUser.CreateSubKey(RunKey);
                if (enabled) key.SetValue("VakaVPN",StartupCommand);
                else key.DeleteValue("VakaVPN",false);
                minimized.IsEnabled=enabled;
            } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException) {
                launch.IsChecked=!enabled;
                Message.Text="Windows не сохранила настройку автозапуска.";
            }
        };
        DetailContent.Children.Add(launch);
        DetailContent.Children.Add(minimized);
        var connect=new CheckBox { Content="Подключать последний VPN при запуске", IsChecked=state.AutoConnect, Style=(Style)FindResource("OrbitSwitch") };
        connect.Click += (_, _) => Save(state with {AutoConnect=connect.IsChecked==true});
        DetailContent.Children.Add(connect);
        var motion=new CheckBox { Content="Анимация подключения", IsChecked=!state.DisableImpulse, Style=(Style)FindResource("OrbitSwitch") };
        motion.Click += (_, _) => Save(state with {DisableImpulse=motion.IsChecked!=true});
        DetailContent.Children.Add(motion);
        var exit=new Button { Content="Завершить работу приложения" };
        exit.Click += (_, _) => ExitClient();
        DetailContent.Children.Add(exit);
    }
}
