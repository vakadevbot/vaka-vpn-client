using System.Windows;
using System.Windows.Media;

namespace VakaVPN;

public partial class NoticeDialog : Window
{
    internal NoticeDialog(Window owner,string title,string text,bool failure,bool alternatives=false)
    {
        InitializeComponent();Owner=owner;Heading.Text=title;Body.Text=text;
        SourceLabel.Text=failure?"Подключение VPN":"Сообщение администратора";
        if(failure)Symbol.Data=Geometry.Parse("M2,5 A2,2 0 1 1 6,5 A2,2 0 1 1 2,5 M18,17 A2,2 0 1 1 22,17 A2,2 0 1 1 18,17 M6,5 H15 A3,3 0 0 1 15,11 H9 A3,3 0 0 0 9,17 H18");
        Confirm.Content=failure?(alternatives?"Выбрать другое подключение":"Понятно"):"Прочитано";
        Later.Visibility=alternatives?Visibility.Visible:Visibility.Collapsed;
    }
    internal static NoticeDialog PauseForProbe(Window owner, string name)
    {
        var dialog = ForProbe(owner, "Отключить VPN на время проверки?",
            $"Проверим «{name}». Во время проверки трафик может идти без VPN. Затем автоматически восстановим текущее подключение.", true);
        dialog.Confirm.Content = "Отключить и проверить";
        dialog.Later.Content = "Отмена";
        return dialog;
    }

    internal static NoticeDialog ForProbe(Window owner, string title, string result, bool connect)
    {
        var dialog = new NoticeDialog(owner, title, result, false);
        dialog.SourceLabel.Text = "Проверка подключения";
        dialog.Confirm.Content = connect ? "Подключиться" : "Закрыть";
        dialog.Later.Visibility = connect ? Visibility.Visible : Visibility.Collapsed;
        return dialog;
    }

    internal NoticeDialog(string title,string text)
    {
        InitializeComponent();
        WindowStartupLocation=WindowStartupLocation.CenterScreen;
        ShowInTaskbar=true;
        Icon=System.Windows.Media.Imaging.BitmapFrame.Create(new Uri("pack://application:,,,/VakaVPN;component/brand.ico"));
        SourceLabel.Text="VakaVPN";
        Heading.Text=title;
        Body.Text=text;
        Confirm.Content="Закрыть";
        Later.Visibility=Visibility.Collapsed;
    }

    private void Accept(object sender,RoutedEventArgs args)=>DialogResult=true;
}
