using System.Windows;

namespace VakaVPN;

public partial class BindingDialog : Window
{
    internal BindingDialog(Window owner, string device, bool pending)
    {
        InitializeComponent();
        Owner = owner;
        Width = Math.Min(Width, owner.ActualWidth);
        Title = Heading.Text = pending ? "Начать привязку заново?" : "Сбросить привязку?";
        Explanation.Text = pending
            ? $"Текущий код для «{device}» перестанет использоваться. Вы сможете подтвердить новый код в кабинете."
            : $"Профиль «{device}» будет удалён с компьютера. Активный VPN отключится.";
        ConfirmAction.Content = pending ? "Начать заново" : "Сбросить привязку";
    }

    internal BindingDialog(Window owner,string connection){
        InitializeComponent();
        Owner=owner;
        Width=Math.Min(Width,owner.ActualWidth);
        Title=Heading.Text="Переключиться на «"+connection+"»?";
        Explanation.Text="Во время переключения VPN ненадолго отключится и подключится снова автоматически.";
        ConfirmAction.Content="Переключить";
    }

    internal BindingDialog(Window owner, string title, string explanation, string confirm)
    {
        InitializeComponent();
        Owner = owner;
        Width = Math.Min(Width, owner.ActualWidth);
        Title = Heading.Text = title;
        Explanation.Text = explanation;
        ConfirmAction.Content = confirm;
        if (confirm == "Удалить навсегда") {
            ConfirmAction.Background = new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(229,160,170));
            ConfirmAction.Foreground = new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(48,23,29));
        }
    }

    private void Confirm(object sender, RoutedEventArgs e) => DialogResult = true;
}
