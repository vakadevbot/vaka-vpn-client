using System.Net.Sockets;
using System.Globalization;
using System.Text.RegularExpressions;
using System.Windows;
using W = System.Windows.Controls;

namespace VakaVPN;

public partial class TrafficDialog : W.UserControl
{
    internal TrafficPolicy Result {get; private set;}
    private readonly TrafficPolicy[] profiles;
    private TrafficPolicy[] personal, local;
    private readonly Action<TrafficPolicy[]> saveLocal;
    private readonly Identity? identity;
    private bool apps, via;
    private string[] choices = [];

    public event EventHandler? Saved;
    private readonly bool killOnly;
    internal TrafficDialog(TrafficPolicy policy,TrafficPolicy[] profiles, TrafficPolicy[] personal,
        TrafficPolicy[] local, Identity? identity, Action<TrafficPolicy[]> saveLocal,bool killOnly){
        InitializeComponent(); this.killOnly=killOnly;
        Kill.Visibility=KillHint.Visibility=killOnly?Visibility.Visible:Visibility.Collapsed;Split.Visibility=killOnly?Visibility.Collapsed:Visibility.Visible;
        Result=policy.Separate();this.profiles=profiles;this.personal=personal;this.local=local;
        this.identity=identity;this.saveLocal=saveLocal;
        DrawTemplates(); Draw();
    }
    internal event Action<string,string>? Navigated;
    private void Section(W.StackPanel panel,string title,string back){
        Form.Visibility=panel==Form?Visibility.Visible:Visibility.Collapsed;
        Library.Visibility=panel==Library?Visibility.Visible:Visibility.Collapsed;
        Preview.Visibility=panel==Preview?Visibility.Visible:Visibility.Collapsed;
        Error.Text="";Navigated?.Invoke(title,back);
    }
    private void OpenLibrary(object sender,RoutedEventArgs args){
        Capture();Section(Library,"Шаблоны","Правила трафика");
    }
    internal bool Back(){
        if(Preview.IsVisible){Section(Library,"Шаблоны","Правила трафика");return true;}
        if(Library.IsVisible){Section(Form,"Правила трафика","Настройки");return true;}
        return false;
    }
    private void ShowTemplate(TrafficPolicy policy,string source){
        var item=policy.Separate();Preview.Children.Clear();
        Section(Preview,item.Name,"Шаблоны");
        Preview.Children.Add(new W.TextBlock{Text=source,Style=(Style)FindResource("Hint")});
        foreach(var (label,values) in new[]{("В обход VPN",item.Sites),("Через VPN",item.VpnSites),("Android · в обход VPN",item.AndroidApps),("Android · через VPN",item.VpnAndroidApps),("Windows · в обход VPN",item.WindowsApps),("Windows · через VPN",item.VpnWindowsApps)}){
            Preview.Children.Add(new W.TextBlock{Text=label,Style=(Style)FindResource("Hint")});
            Preview.Children.Add(new W.TextBlock{Text=values is {Length:>0}?string.Join(", ",values):"—"});
        }
        var apply=new W.Button{Content="Использовать правила",Style=(Style)FindResource("Primary")};
        apply.Click+=(_,_)=>{Result=item with{Split=true,KillSwitch=Kill.IsChecked==true};TemplateName.Text=item.Name;Draw();Section(Form,"Правила трафика","Настройки");};
        Preview.Children.Add(apply);
    }
    private void DrawTemplates(){
        Profiles.Children.Clear();
        foreach(var (title, items) in new[]{("Встроенные",profiles),("Личные в облаке",personal),("На этом устройстве",local)}){
            Profiles.Children.Add(new W.TextBlock{Text=title, Margin=new Thickness(4,8,0,2)});
            if(items.Length==0)Profiles.Children.Add(new W.TextBlock{Text="Пока пусто",Style=(Style)FindResource("Hint")});
            foreach(var item in items){
                var row=new W.Button{Content=item.Name};
                row.Click+=(_,_)=>ShowTemplate(item,title);
                Profiles.Children.Add(row);
            }
        }
        Publish.IsEnabled=identity!=null;
    }
    private void StoreLocal(object s,RoutedEventArgs e)=>Store(false);
    private void StoreCloud(object s,RoutedEventArgs e)=>Store(true);
    private async void Store(bool cloud){
        Capture();
        string name=TemplateName.Text.Trim();
        if(name.Length is 0 or >80){Error.Text="Введите название до 80 символов";return;}
        var items=cloud?personal:local;
        var item=Result with{Name=name,Id=items.FirstOrDefault(x=>x.Name==name)?.Id??Guid.NewGuid().ToString()};
        var updated=items.Where(x=>x.Id!=item.Id).Append(item).ToArray();
        try{
            if(cloud){
                if(identity==null)return;
                Publish.IsEnabled=false;
                await Panel.WorkspaceAction(identity,"traffic-template",new {id=item.Id,name=item.Name,site_action="direct",app_action="direct",
                    sites=item.Sites??[],vpn_sites=item.VpnSites??[],windows_apps=item.WindowsApps??[],vpn_windows_apps=item.VpnWindowsApps??[],
                    android_apps=item.AndroidApps??[],vpn_android_apps=item.VpnAndroidApps??[]});
                personal=updated;
            }else{saveLocal(updated);local=updated;}
            DrawTemplates(); Error.Text=cloud?"Шаблон опубликован":"Шаблон сохранён";
        }catch(Exception){Error.Text="Не удалось сохранить шаблон";}finally{Publish.IsEnabled=identity!=null;}
    }
    private void Accent(W.Button btn,bool selected) => btn.Style=selected?(Style)FindResource("Primary"):(Style)FindResource(typeof(W.Button));
    private void Draw(){
        Kill.IsChecked=Result.KillSwitch;Split.IsChecked=Result.Split;Editor.Visibility=Result.Split && !killOnly?Visibility.Visible:Visibility.Collapsed;
        ProfilePicker.Content="Шаблоны · "+Result.Name;
        RulesLabel.Text=apps?"Исполняемые файлы Windows":"Домены и IP-подсети";
        Entries.Text=string.Join(Environment.NewLine,(apps?Result.WindowsApps:Result.Sites)??[]);
        VpnEntries.Text=string.Join(Environment.NewLine,(apps?Result.VpnWindowsApps:Result.VpnSites)??[]);
        Chooser.Header=apps?"Выбрать приложение":"Выбрать сайт из профилей";
        Chooser.IsExpanded=false;Error.Text="";
        Accent(AppsButton,apps);Accent(SitesButton,!apps);

    }
    private void Capture(){
        static string[] Values(W.TextBox field)=>field.Text.Split('\n',StringSplitOptions.RemoveEmptyEntries|StringSplitOptions.TrimEntries).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        Result=(apps ? Result with{WindowsApps=Values(Entries),VpnWindowsApps=Values(VpnEntries)}
            : Result with{Sites=Values(Entries),VpnSites=Values(VpnEntries)}) with{Split=Split.IsChecked==true,KillSwitch=Kill.IsChecked==true};
    }
    private void Toggle(object s,RoutedEventArgs e){Capture();Draw();}
    private void SitesTab(object s,RoutedEventArgs e){Capture();apps=false;Draw();}
    private void AppsTab(object s,RoutedEventArgs e){Capture();apps=true;Draw();}
    private void PickRules(object s,RoutedEventArgs e){
        via=(string)((W.Button)s).Tag=="vpn";Chooser.Header=via?"Через VPN · из списка":"В обход VPN · из списка";
        Chooser.IsExpanded=true;Chooser.BringIntoView();
    }
    private void ExpandChoices(object s,RoutedEventArgs e){
        var available=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach(var profile in profiles.Concat(personal).Concat(local)){available.UnionWith((apps?profile.WindowsApps:profile.Sites)??[]);available.UnionWith((apps?profile.VpnWindowsApps:profile.VpnSites)??[]);}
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
                var field=via?VpnEntries:Entries;
                var rows=field.Text.Split('\n',StringSplitOptions.RemoveEmptyEntries|StringSplitOptions.TrimEntries);
                if(!rows.Contains(value,StringComparer.OrdinalIgnoreCase))field.Text=string.Join(Environment.NewLine,rows.Append(value));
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
            if((Result.WindowsApps?.Length??0)>250||(Result.Sites?.Length??0)>250||(Result.VpnSites?.Length??0)>250||(Result.VpnWindowsApps?.Length??0)>250)throw new FormatException("Допустимо до 250 правил в списке");
            if((Result.WindowsApps??[]).Concat(Result.VpnWindowsApps??[]).Any(x=>x.Length>255||!x.EndsWith(".exe",StringComparison.OrdinalIgnoreCase)||x.IndexOfAny(Path.GetInvalidFileNameChars())>=0||x.Contains(','))==true)
                throw new FormatException("Укажите имя EXE-файла без пути");
            Result=Result with{Sites=Result.Sites?.Select(Site).ToArray(),VpnSites=Result.VpnSites?.Select(Site).ToArray()};
            Saved?.Invoke(this,EventArgs.Empty);
        }catch(Exception ex) when(ex is ArgumentException or FormatException){Error.Text=ex.Message;}
    }
}
