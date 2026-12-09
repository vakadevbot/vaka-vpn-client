using System.Windows;

namespace VakaVPN;

public partial class App : Application
{
    private Mutex? instance;
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        if (e.Args.FirstOrDefault() == "--apply-update") {
            try { Updates.Finish(e.Args); Shutdown(0); }
            catch { MessageBox.Show("Не удалось заменить EXE. Откройте прежний VakaVPN или скачайте проверенный релиз с GitHub.", "VakaVPN"); Shutdown(1); }
            return;
        }
        if (e.Args.Length > 0) {
            try { Amnezia.Privileged(e.Args); Shutdown(0); }
            catch { Shutdown(1); }
            return;
        }
        instance = new Mutex(true, @"Local\VakaVPN-Window", out bool first);
        if (!first) {
            if (WindowActivation.ShowExisting()) { Shutdown(); return; }
            // The previous process may have exited while its window was being created.
            try { first = instance.WaitOne(0); }
            catch (AbandonedMutexException) { first = true; }
            if (!first) {
                MessageBox.Show("Окно VakaVPN не ответило. Откройте его из области уведомлений.", "VakaVPN");
                Shutdown(1);
                return;
            }
        }
        try { new MainWindow().Show(); }
        catch { MessageBox.Show("Не удалось открыть хранилище VakaVPN этой учётной записи Windows.", "VakaVPN"); Shutdown(1); }
    }
    protected override void OnExit(ExitEventArgs e) { instance?.Dispose(); base.OnExit(e); }
}
