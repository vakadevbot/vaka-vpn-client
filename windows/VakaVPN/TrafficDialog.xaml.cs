using System.Net.Sockets;
using System.Globalization;
using System.Text.RegularExpressions;
using System.Windows;
using W = System.Windows.Controls;

namespace VakaVPN;

public partial class TrafficDialog : Window
{
    internal TrafficPolicy Result {get; private set;}
    private readonly TrafficPolicy[] profiles;
    private bool apps;
    private string[] choices = [];

    internal TrafficDialog(Window owner,TrafficPolicy policy,TrafficPolicy[] profiles){
        InitializeComponent();Owner=owner;Width=Math.Min(Width,owner.ActualWidth);
        MaxHeight=SystemParameters.WorkArea.Height-20;
        Result=policy;this.profiles=profiles;
        foreach(var p in profiles){
            var row=new W.Button{Content=p.Name};
            row.Click+=(_,_)=>{Result=p with{Split=true,KillSwitch=Kill.IsChecked==true};ProfilePicker.IsExpanded=false;Draw();};
            Profiles.Children.Add(row);
        }
        Draw();
    }
    private void Accent(W.Button btn,bool selected) => btn.Style=selected?(Style)FindResource("Primary"):(Style)FindResource(typeof(W.Button));
    private void Draw(){
        Kill.IsChecked=Result.KillSwitch;Split.IsChecked=Result.Split;Editor.Visibility=Result.Split?Visibility.Visible:Visibility.Collapsed;
        ProfilePicker.Visibility=profiles.Length>0?Visibility.Visible:Visibility.Collapsed;ProfilePicker.Header="Профиль · "+Result.Name;
        RulesLabel.Text=apps?"Исполняемые файлы Windows":"Домены и IP-подсети";
        Entries.Text=string.Join(Environment.NewLine,(apps?Result.WindowsApps:Result.Sites)??[]);
        Chooser.Header=apps?"Выбрать приложение":"Выбрать сайт из профилей";
        Chooser.IsExpanded=false;Error.Text="";
        Accent(AppsButton,apps);Accent(SitesButton,!apps);
        var direct=(apps?Result.AppAction:Result.SiteAction)=="direct";Accent(DirectButton,direct);Accent(VPNButton,!direct);
    }
    private void Capture(){
        var values=Entries.Text.Split('\n',StringSplitOptions.RemoveEmptyEntries|StringSplitOptions.TrimEntries).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        Result=(apps?Result with{WindowsApps=values}:Result with{Sites=values}) with{Split=Split.IsChecked==true,KillSwitch=Kill.IsChecked==true};
    }
    private void Toggle(object s,RoutedEventArgs e){Capture();Draw();}
    private void SitesTab(object s,RoutedEventArgs e){Capture();apps=false;Draw();}
    private void AppsTab(object s,RoutedEventArgs e){Capture();apps=true;Draw();}
    private void Mode(string value){Capture();Result=apps?Result with{AppAction=value}:Result with{SiteAction=value};Draw();}
    private void Direct(object s,RoutedEventArgs e)=>Mode("direct");
    private void VPN(object s,RoutedEventArgs e)=>Mode("vpn");

    private void ExpandChoices(object s,RoutedEventArgs e){
        var available=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach(var profile in profiles)available.UnionWith((apps?profile.WindowsApps:profile.Sites)??[]);
        if(apps)foreach(var process in Process.GetProcesses()){
            using(process){
                try{available.Add(process.ProcessName+".exe");}
                catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){}
            }
        }
        choices=available.Order(StringComparer.OrdinalIgnoreCase).ToArray();Query.Clear();ShowChoices();
    }
    private void Search(object s,W.TextChangedEventArgs e){if(IsLoaded)ShowChoices();}
    private void ShowChoices(){
        Choices.Children.Clear();
        foreach(string value in choices.Where(x=>x.Contains(Query.Text.Trim(),StringComparison.OrdinalIgnoreCase))){
            var b=new W.Button{Content=value};b.Click+=(_,_)=>{
                var rows=Entries.Text.Split('\n',StringSplitOptions.RemoveEmptyEntries|StringSplitOptions.TrimEntries);
                if(!rows.Contains(value,StringComparer.OrdinalIgnoreCase))Entries.Text=string.Join(Environment.NewLine,rows.Append(value));
                Chooser.IsExpanded=false;
            };Choices.Children.Add(b);
        }
        if(Choices.Children.Count==0)Choices.Children.Add(new W.TextBlock{Text="Совпадений нет"});
    }
    private static string Site(string raw){
        if(raw.Contains(':')||raw.Contains('/')||Regex.IsMatch(raw,@"^[.0-9]+$")){
            string[] parts=raw.Split('/');
            if(parts.Length>2||!IPAddress.TryParse(parts[0],out var ip)||parts[0].Contains('%')||
                (ip.AddressFamily==AddressFamily.InterNetwork && parts[0]!=ip.ToString())||
                (parts.Length==2&&(!int.TryParse(parts[1],out var n)||n<0||n>(ip.AddressFamily==AddressFamily.InterNetwork?32:128))))
                throw new FormatException("Проверьте IP или подсеть: "+raw);
            return raw;
        }
        bool wild=raw.StartsWith("*.",StringComparison.Ordinal);
        string name=new IdnMapping().GetAscii((wild?raw[2..]:raw).TrimEnd('.')).ToLowerInvariant();
        if(name.Length>253 || !name.Split('.').All(x=>Regex.IsMatch(x,"^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")))
            throw new FormatException("Проверьте домен: "+raw);
        return (wild?"*.":"")+name;
    }
    private void Save(object s,RoutedEventArgs e){
        Capture();
        try{
            if((Result.WindowsApps?.Length??0)>250||(Result.Sites?.Length??0)>250)throw new FormatException("Допустимо до 250 правил в списке");
            if(Result.WindowsApps?.Any(x=>x.Length>255||!x.EndsWith(".exe",StringComparison.OrdinalIgnoreCase)||x.IndexOfAny(Path.GetInvalidFileNameChars())>=0||x.Contains(','))==true)
                throw new FormatException("Укажите имя EXE-файла без пути");
            Result=Result with{Sites=Result.Sites?.Select(Site).ToArray()};
            DialogResult=true;
        }catch(Exception ex) when(ex is ArgumentException or FormatException){Error.Text=ex.Message;}
    }
}
