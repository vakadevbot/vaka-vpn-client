using System.Windows;
using System.ServiceProcess;
using Stage = VakaVPN.ImpulseView.Stage;

namespace VakaVPN;

public partial class MainWindow
{
    private void DrawImpulse(ServiceControllerStatus? service, bool settingsOpen)
    {
        bool loading=connectionChoice!=null;
        bool visible=!settingsOpen && (page==1 || choosingConnection || loading && profile==null)
            && (loading || profile!=null);
        ImpulseCard.Visibility=Visible(visible);
        if(!visible)return;
        bool running=Amnezia.IsActive(service);
        Stage stage;
        string text;
        if(loading){
            bool cancel=selectionCancellation?.IsCancellationRequested==true;
            stage=cancel?Stage.Stopping:loadingSelection?Stage.Opening:Stage.Error;
            text=cancel?"Отменяем переключение…":loadingSelection?"Запрашиваем профиль у панели…"
                :"Панель не выдала профиль. Новый туннель не запущен.";
        } else if(stopping || service==ServiceControllerStatus.StopPending){
            stage=Stage.Stopping;
            text="Отключаем VPN…";
        } else if(!running && !targetOn && !changingTunnel){
            stage=Stage.Off;
            text=CurrentUnavailable?"Подключение недоступно":"VPN выключен";
        } else if(service==ServiceControllerStatus.Running && tunnelVerified && !changingTunnel){
            stage=Stage.Online;
            text="VPN подключён · Интернет доступен";
        } else if(failures>=2){
            stage=Stage.Error;
            text=running?"Нет ответа при проверке интернета через VPN. Повторяем подключение…"
                :"Не удалось запустить туннель. Повторяем попытку…";
        } else if(service==ServiceControllerStatus.Running && !changingTunnel){
            stage=Stage.Checking;
            text="Проверяем доступ в интернет через VPN…";
        } else {
            stage=Stage.Opening;
            text="Запускаем VPN…";
        }
        ImpulseTitle.Text=connectionChoice?.Name??profile?.ConnectionName??"VPN";
        ImpulseStatus.Text=text;
        ImpulseStatus.Foreground=stage==Stage.Error?ImpulseView.Red:stage==Stage.Online?ImpulseView.Green:ImpulseView.Gray;
        Impulse.Update(connectionChoice?.Id??profile!.Connection,loading?new[]{"Панель"}:profile?.Route,
            stage,!state.DisableImpulse);
        ImpulseAction.Visibility=Visible(!loading);
        ImpulseAction.IsEnabled=Orbit.Action.IsEnabled;
        ImpulseAction.Content=stage==Stage.Online?"Отключить VPN":
            running || targetOn?"Отменить подключение":"Подключить VPN";
    }
}
