using System.Windows;
using System.Windows.Controls;
using System.Windows.Media.Animation;
using System.Windows.Threading;
using W = System.Windows.Controls;

namespace VakaVPN;

public partial class MainWindow
{
    private static string Bytes(long value) => value switch {
        >= 1_000_000_000 => $"{value / 1e9:F2} ГБ", >= 1_000_000 => $"{value / 1e6:F2} МБ",
        >= 1_000 => $"{value / 1e3:F1} КБ", _ => $"{value} Б"
    };

    private void RouteSessionDetails(Profile current)
    {
        var speed=DetailValue(DetailContent,"Скорость ↓ / ↑","—");
        var volume=DetailValue(DetailContent,"Получено / отправлено","—");
        var start=DetailValue(DetailContent,"Начало сеанса","—");
        var duration=DetailValue(DetailContent,"Длительность","—");
        var tick=new DispatcherTimer{Interval=TimeSpan.FromSeconds(1)};
        void Refresh(){
            var session=SessionMatches(current)?state.Session:null;
            var elapsed=DateTimeOffset.UtcNow-(session?.Since??DateTimeOffset.UtcNow);
            start.Text=session?.Since.LocalDateTime.ToString("g")??"Нет активного сеанса";
            duration.Text=session is null?"—":$"{Math.Max(0,(long)elapsed.TotalHours):00}:{Math.Max(0,elapsed.Minutes):00}:{Math.Max(0,elapsed.Seconds):00}";
            var sample=session==null?null:meter.For(current.Connection);
            speed.Text=sample!=null && Rate.Text.Length>0?Rate.Text:"—";
            volume.Text=sample==null?"—":Bytes(sample.Rx)+" / "+Bytes(sample.Tx);
        }
        Refresh();tick.Tick+=(_,_)=>Refresh();
        speed.Loaded+=(_,_)=>tick.Start();speed.Unloaded+=(_,_)=>tick.Stop();
        if(speed.IsLoaded)tick.Start();
        if(state.Device is {} identity && current.Connection>0){
            var complaint=new W.Button{Content="⚠️ Пожаловаться"};
            complaint.Click+=(_,_)=>ReportProblem(current,identity);
            DetailContent.Children.Add(complaint);
        }
    }

    private void ReportProblem(Profile current, Identity identity)
    {
        ShowDetail("complaint","Проблема с подключением");
        BackDetail.Content="‹  Текущее подключение";
        var name=current.ConnectionName??current.Device;
        DetailContent.Children.Add(new W.TextBlock{Text=$"Опишите проблему с подключением «{name}».",TextWrapping=TextWrapping.Wrap});
        var input=new W.TextBox{AcceptsReturn=true,MinLines=4,MaxLength=3000,TextWrapping=TextWrapping.Wrap};
        System.Windows.Automation.AutomationProperties.SetName(input,"Описание проблемы");
        var feedback=new W.TextBlock{Style=(Style)FindResource("Hint")};
        var send=new W.Button{Content="Отправить",Style=(Style)FindResource("Primary")};
        DetailContent.Children.Add(input);DetailContent.Children.Add(feedback);DetailContent.Children.Add(send);
        string previous="";Guid request=Guid.Empty;
        send.Click+=async (_,_)=>{
            string message=input.Text.Trim();
            if(message.Length==0){feedback.Text="Опишите проблему";input.Focus();return;}
            if(previous!=message){request=Guid.NewGuid();previous=message;}
            input.IsEnabled=send.IsEnabled=false;feedback.Text="Отправляем…";
            try{
                var result=await ClientFeedback.Post(identity,$"connections/{current.Connection}/complaints",new {message,platform="windows",@event=request});
                if(!result.TryGetProperty("received",out var accepted) || accepted.ValueKind!=JsonValueKind.True)
                    throw new InvalidDataException("Панель не подтвердила приём");
                if(!send.IsVisible)return;
                ShowRoute(this,new RoutedEventArgs());
                var receipt=new NoticeDialog(this,"Жалоба отправлена",$"Мы рассмотрим обращение и разберёмся в проблеме с подключением «{name}».",false);
                receipt.SourceLabel.Text="Обращение принято";receipt.Confirm.Content="Готово";
                if(SystemParameters.ClientAreaAnimation)receipt.Loaded+=(_,_)=>receipt.BeginAnimation(OpacityProperty,new DoubleAnimation(0,1,TimeSpan.FromMilliseconds(240)));
                receipt.ShowDialog();
            }catch(Exception){feedback.Text="Не удалось отправить жалобу. Повторите попытку.";}
            finally{send.IsEnabled=input.IsEnabled=true;}
        };
    }
}
