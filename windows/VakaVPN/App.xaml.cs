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
            catch(Exception error) {
                string reason=error.GetType().Name;
                try {
                    reason=Updates.RecordReplacementFailure(error);
                } catch(Exception diagnostic) when(diagnostic is IOException or UnauthorizedAccessException or CryptographicException or JsonException){
                    ClientJournal.Record("Обновление · "+reason);
                }
                new NoticeDialog("Не удалось обновить приложение","Повторите установку из прежней версии VakaVPN. "+reason).ShowDialog();
                Shutdown(1);
            }
            return;
        }
        bool afterUpdate = e.Args is ["--after-update"] or ["--after-update", "--background"];
        bool background = e.Args is ["--background"] or ["--after-update", "--background"];
        if (!afterUpdate && !background && e.Args.Length > 0 && !(e.Args.Length == 1 && e.Args[0] == "vakavpn://authorized/") && !(e.Args.Length == 1 && e.Args[0] == "vakavpn://authorized")) {
            try { Amnezia.Privileged(e.Args); Shutdown(0); }
            catch { Shutdown(1); }
            return;
        }
        instance = new Mutex(true, @"Local\VakaVPN-Window", out bool first);
        if (!first) {
            if (background || WindowActivation.ShowExisting()) { Shutdown(); return; }
            // The previous process may have exited while its window was being created.
            try { first = instance.WaitOne(0); }
            catch (AbandonedMutexException) { first = true; }
            if (!first) {
                new NoticeDialog("Окно VakaVPN не ответило", "Откройте приложение из области уведомлений.").ShowDialog();
                Shutdown(1);
                return;
            }
        }
        try {
            using var protocol = Microsoft.Win32.Registry.CurrentUser.CreateSubKey(@"Software\Classes\vakavpn");
            protocol.SetValue("", "URL:VakaVPN");
            protocol.SetValue("URL Protocol", "");
            using var command = protocol.CreateSubKey(@"shell\open\command");
            command.SetValue("", $"\"{Environment.ProcessPath}\" \"%1\"");
        } catch (Exception ex) when (ex is UnauthorizedAccessException or System.Security.SecurityException or IOException) { }
        try { new MainWindow(background, afterUpdate).Show(); }
        catch { new NoticeDialog("Не удалось открыть VakaVPN", "Проверьте доступ к хранилищу приложения в этой учётной записи Windows.").ShowDialog(); Shutdown(1); }
    }
    protected override void OnExit(ExitEventArgs e) { instance?.Dispose(); base.OnExit(e); }
}
