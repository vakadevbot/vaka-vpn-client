using System.Drawing;
using System.ServiceProcess;
using System.Windows;
using Forms = System.Windows.Forms;

namespace VakaVPN;

public partial class MainWindow
{
    private bool TrayActionsAvailable => !exiting && !resetting && !installingUpdate &&
        !changingTunnel && !switchOperation.HasValue && (!busy || polling != null) &&
        !OwnedWindows.OfType<Window>().Any(window => window.IsVisible);

    private (bool Disconnect, bool Enabled) TrayTunnelAction()
    {
        var status = Amnezia.Status();
        bool disconnect = targetOn || Amnezia.IsActive(status);
        bool changing = status is ServiceControllerStatus.StartPending or ServiceControllerStatus.StopPending;
        return (disconnect, TrayActionsAvailable && !changing && (disconnect || profile != null && !CurrentUnavailable));
    }

    private Forms.ContextMenuStrip CreateTrayMenu()
    {
        var menu = new Forms.ContextMenuStrip {
            AccessibleName = "VakaVPN", ShowImageMargin = false, ShowCheckMargin = false
        };
        if (!Forms.SystemInformation.HighContrast) {
            menu.ForeColor = Color.FromArgb(244, 241, 250);
            menu.Renderer = new Forms.ToolStripProfessionalRenderer(new TrayColors());
        }

        menu.Items.Add("Открыть VakaVPN", null, (_, _) => RestoreFromTray());
        var tunnel = new Forms.ToolStripMenuItem();
        menu.Items.Add(tunnel);
        var settings = menu.Items.Add("Настройки", null, (_, _) => {
            RestoreFromTray();
            if (TrayActionsAvailable) SettingsMenu();
        });
        menu.Items.Add(new Forms.ToolStripSeparator());
        var exit = menu.Items.Add("Выйти из приложения", null, (_, _) => {
            if (TrayActionsAvailable) ExitClient();
        });

        bool offeredDisconnect = false;
        menu.Opening += (_, _) => {
            var action = TrayTunnelAction();
            offeredDisconnect = action.Disconnect;
            tunnel.Text = offeredDisconnect ? "Отключить VPN" : "Подключить VPN";
            tunnel.Enabled = action.Enabled;
            settings.Enabled = exit.Enabled = TrayActionsAvailable;
        };
        tunnel.Click += async (_, _) => {
            var action = TrayTunnelAction();
            if (!action.Enabled || action.Disconnect != offeredDisconnect) return;
            await SetTunnelEnabled(!offeredDisconnect);
            if (!exiting && !IsVisible && !string.IsNullOrWhiteSpace(Message.Text))
                tray.ShowBalloonTip(5000, "VakaVPN", Message.Text, Forms.ToolTipIcon.Info);
        };
        return menu;
    }

    private sealed class TrayColors : Forms.ProfessionalColorTable
    {
        public override Color ToolStripDropDownBackground => Color.FromArgb(31, 28, 41);
        public override Color MenuBorder => Color.FromArgb(69, 61, 81);
        public override Color MenuItemSelected => Color.FromArgb(66, 51, 82);
        public override Color MenuItemBorder => Color.FromArgb(171, 135, 205);
        public override Color SeparatorDark => MenuBorder;
        public override Color SeparatorLight => ToolStripDropDownBackground;
    }
}
