using System.Windows;
using System.Windows.Media.Animation;

namespace VakaVPN;

public partial class MainWindow
{
    private int shownStep=-2;
    private const string RouteHelp="Русский VPN даёт российский адрес выхода. Каскадный VPN передаёт трафик через несколько узлов. Выберите доступный вам маршрут.";
    private void SetGuide(int step) => Save(state with {GuideStep=step});

    private void DrawGuide()
    {
        if(state.GuideStep==5 && tunnelVerified && profile!=null && SessionMatches(profile))SetGuide(6);
        if(state.GuideStep==3 && profile?.TrafficAccess=="hidden")SetGuide(4);
        int step=state.GuideStep;
        bool inForm=detail=="new" && step==2;
        GuideCard.Visibility=Visible(step is >=0 and <=8 && (Settings.Visibility!=Visibility.Visible || inForm));
        if(GuideCard.Visibility!=Visibility.Visible)return;
        bool bound=workspace?.Device!=null,create=workspace is {CanCreateConnection:true,Routes.Length:>0};
        (GuideTitle.Text,GuideCopy.Text,GuideNext.Content)=step switch {
            0=>("Освоиться в VakaVPN?","Вместе выберем маршрут, включим VPN и проверим связь.","Начать обучение"),
            1=>("Переход между экранами",bound?"Перейдите к подключениям колесом мыши или стрелкой вправо. Точки внизу показывают текущий экран.":"Войдите в браузере и выберите устройство в приложении. Затем попробуем навигацию.",bound?"К подключениям":""),
            2=>("Создайте подключение",create?RouteHelp:"Новые подключения сейчас недоступны. Выберите готовое подключение или дождитесь согласования заявки.",inForm?"":create?"Новое подключение":profile!=null?"Использовать текущее":""),
            3=>("Настройте трафик","Вы можете задать сайты и приложения для VPN и прямого доступа. Откройте правила и затем вернитесь к обучению.","Правила трафика"),
            4=>("Включать VPN автоматически?","Посмотрите варианты запуска при входе в Windows. Включайте только то, что вам подходит.","Настроить автозапуск"),
            5=>("Включите VPN",profile==null || CurrentUnavailable?"Выберите доступное подключение в списке. Заявку можно использовать после одобрения.":"Нажмите круг на главной. Когда туннель заработает, он засветится.",profile==null || CurrentUnavailable?"К подключениям":targetOn?"":"Включить VPN"),
            6=>("Откройте карточку подключения","Нажмите название маршрута под кругом. В карточке видны адреса, скорость и длительность сеанса.","Открыть карточку"),
            7=>("Проверьте доступность","Перейдите на экран сервисов. Цвет, время ответа и имя подключения показывают результат каждой проверки.","К сервисам"),
            _=>("Обучение пройдено","Вы можете повторить проверку сервисов в любое время.","Готово")
        };
        GuideNumber.Text=step==0?"Знакомство с приложением":step==8?"Готово":$"Шаг {step} из 7";
        GuideNext.Visibility=Visible(!string.IsNullOrEmpty(GuideNext.Content as string));
        GuideLater.Visibility=Visible(step==4);
        GuideSkip.Visibility=Visible(step!=8);GuideSkip.Content=step==0?"Пропустить обучение":"Пропустить";
        if(shownStep!=step && SystemParameters.ClientAreaAnimation)GuideCard.BeginAnimation(OpacityProperty,new DoubleAnimation(.2,1,TimeSpan.FromMilliseconds(220)));
        shownStep=step;
    }
    private void SkipGuide(object s,RoutedEventArgs e){SetGuide(-1);DrawGuide();}
    private void GuideLaterClick(object s,RoutedEventArgs e){SetGuide(5);OpenPage(0);}
    private async void GuideAction(object s,RoutedEventArgs e)
    {
        switch(state.GuideStep){
            case 0:SetGuide(1);DrawGuide();break;
            case 1:OpenPage(1);break;
            case 2:
                if(workspace is {CanCreateConnection:true,Routes.Length:>0})NewConnection(s,e);
                else if(profile!=null){SetGuide(3);DrawGuide();}
                break;
            case 3:TrafficPage(false);break;
            case 4:StartupSettings();break;
            case 5:
                if(profile==null||CurrentUnavailable){OpenPage(1);break;}
                OpenPage(0);await SetTunnelEnabled(true);break;
            case 6:ShowRoute(s,e);break;
            case 7:OpenPage(2);break;
            case 8:SkipGuide(s,e);break;
        }
    }
}
