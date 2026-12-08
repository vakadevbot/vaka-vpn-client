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

    private void Confirm(object sender, RoutedEventArgs e) => DialogResult = true;
}
