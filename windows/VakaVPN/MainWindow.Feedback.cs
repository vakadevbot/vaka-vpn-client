using System.ServiceProcess;
using System.Net.NetworkInformation;
using System.Windows;

namespace VakaVPN;

public partial class MainWindow
{
    private readonly ClientThroughput meter=new();
    private bool measuring;
    private async Task Measure(Identity d,Profile current,int generation){
        measuring=true;
        try{
            var sample=await Task.Run(()=>ClientThroughput.Read(Amnezia.TrafficActive));
            if(generation!=intentGeneration || profile?.Connection!=current.Connection || !tunnelVerified)return;
            if(sample==null)meter.Reset();
            Rate.Text=sample==null?"":meter.Observe(sample,d,current);
            Rate.Visibility=Visible(Rate.Text.Length>0);
        }catch(NetworkInformationException){meter.Reset();Rate.Visibility=Visibility.Collapsed;}
        finally{measuring=false;}
    }
    private readonly Guid visit = Guid.NewGuid();
    private DateTime nextInbox, nextProbe, sinceFailure;
    private bool inboxBusy, probeBusy, targetOn, tunnelVerified, failureReported, desiredInitialized;
    private int failures, attempts, intentGeneration;
    private string? pendingFailure;
    private void FeedbackTick()
    {
        if (state.Device is not {} d || profile==null)return;
        if(!desiredInitialized){targetOn=Amnezia.IsActive(Amnezia.Status());desiredInitialized=true;}
        if(tunnelVerified && !measuring && !changingTunnel)_=Measure(d,profile,intentGeneration);
        if(!tunnelVerified){meter.Reset();Rate.Visibility=Visibility.Collapsed;}
        if(!inboxBusy && DateTime.UtcNow>=nextInbox && IsVisible && IsActive && OwnedWindows.Count==0)
            _=PollInbox(d);
        if(!probeBusy && targetOn && !changingTunnel && !busy && nextProbe<=DateTime.UtcNow)
            _=Probe(d,profile,intentGeneration);
    }

    private async Task PollInbox(Identity d)
    {
        inboxBusy=true;nextInbox=DateTime.UtcNow.AddSeconds(60);
        var visitBody=new {session=visit,platform="windows"};
        try {
            await ClientFeedback.Flush(d);
            if(pendingFailure!=null){
                var text=pendingFailure;pendingFailure=null;OfferRoute(text);
                return;
            }
            var version=typeof(MainWindow).Assembly.GetName().Version!.ToString(3);
            if(state.SeenRelease!=version){
                try {
                    var note=await ClientFeedback.Post(d,"release-notes",new {platform="windows",version});
                    if(note.ValueKind==JsonValueKind.Object && note.TryGetProperty("title",out var title)
                        && note.TryGetProperty("body",out var body) && IsActive && IsVisible
                        && OwnedWindows.Count==0 && state.Device?.Challenge==d.Challenge){
                        var release=new NoticeDialog(this,title.GetString()!,body.GetString()!,false);
                        release.SourceLabel.Text="VakaVPN · "+version;
                        release.Confirm.Content="Понятно";
                        release.Symbol.Data=System.Windows.Media.Geometry.Parse("M12,1 L15,9 L23,12 L15,15 L12,23 L9,15 L1,12 L9,9 Z");
                        release.ShowDialog();
                        Save(state with { SeenRelease=version });
                        nextInbox=DateTime.UtcNow.AddSeconds(2);
                        return;
                    }
                } catch(Exception e) when(e is HttpRequestException or TaskCanceledException or JsonException or IOException) {}
            }
            var item=await ClientFeedback.Post(d,"notices",visitBody);
            if(item.ValueKind!=JsonValueKind.Object || !IsVisible || !IsActive || state.Device?.Challenge!=d.Challenge)return;
            var path="notices/"+item.GetProperty("id").GetInt32();
            var shown=await ClientFeedback.Post(d,path+"/show",visitBody);
            if(!shown.GetProperty("show").GetBoolean() || !IsVisible || state.Device?.Challenge!=d.Challenge)return;
            var dialog=new NoticeDialog(this,item.GetProperty("title").GetString()!,item.GetProperty("body").GetString()!,false);
            if(dialog.ShowDialog()==true) ClientFeedback.Enqueue(d,path+"/read",visitBody);
            nextInbox=DateTime.UtcNow.AddSeconds(2);
        } catch(Exception ex) when (ex is HttpRequestException or TaskCanceledException or JsonException or IOException) {}
        finally{inboxBusy=false;}
    }

    private void OfferRoute(string text)
    {
        if(new NoticeDialog(this,"Не удалось подключиться",text,true,true).ShowDialog()==true)
            OpenPage(1);
    }

    private void TunnelIntent(bool on)
    {
        restoringSession=false;
        desiredInitialized=true;targetOn=on;intentGeneration++;nextProbe=DateTime.MinValue;
        failures=0;attempts=on?1:0;sinceFailure=DateTime.UtcNow;failureReported=false;
        pendingFailure=null;tunnelVerified=false;meter.Reset();Rate.Visibility=Visibility.Collapsed;
        if (state.Session != null) Save(state with {Session=null});
    }

    private async Task Probe(Identity d,Profile current,int generation)
    {
        probeBusy=true;
        try {
            var service=Amnezia.Status();
            bool ok=service==ServiceControllerStatus.Running && await TunnelInternet.Available(current,CancellationToken.None);
            if(generation!=intentGeneration || profile?.Config!=current.Config || state.Device?.Challenge!=d.Challenge || changingTunnel)return;
            if(ok){
                if(!tunnelVerified)ClientJournal.Record(failures>0?"Интернет через VPN восстановлен":"Интернет через VPN подтверждён");
                if (!SessionMatches(current)) Save(state with {Session=new TunnelSession(d.Challenge,current.Connection,DateTimeOffset.UtcNow)});
                restoringSession=false;
                failures=0;attempts=0;failureReported=false;tunnelVerified=true;pendingFailure=null;
                sinceFailure=DateTime.MinValue;nextProbe=DateTime.UtcNow.AddSeconds(12);return;
            }
            if(sinceFailure==DateTime.MinValue)sinceFailure=DateTime.UtcNow;
            failures++;
            if(failures<2){nextProbe=DateTime.UtcNow.AddSeconds(1);return;}
            if(failures==2){
                ClientJournal.Record("Интернет недоступен · переподключаем VPN");
                if(!IsVisible)tray.ShowBalloonTip(5000,"VakaVPN","Интернет недоступен · переподключаем VPN",System.Windows.Forms.ToolTipIcon.Warning);
            }
            tunnelVerified=false; restoringSession=false;
            if (state.Session!=null) Save(state with {Session=null});
            int seconds=(int)Math.Min(604800,(DateTime.UtcNow-sinceFailure).TotalSeconds);
            if(!failureReported && (attempts>=3 || seconds>=45)){
                failureReported=true;
                var text=$"Извините, не удалось подключиться. Попыток: {Math.Max(attempts,1)}. Ожидание: {seconds} с.";
                ClientFeedback.Enqueue(d,"diagnostics",new {connection=current.Connection,context=current.DiagnosticContext,@event=Guid.NewGuid(),platform="windows",
                    version=typeof(MainWindow).Assembly.GetName().Version!.ToString(3),reason="no_internet",attempts=Math.Clamp(attempts,1,10000),seconds,
                    occurred=DateTimeOffset.UtcNow.ToUnixTimeSeconds()});
                if(IsVisible && IsActive)OfferRoute(text);
                else {pendingFailure=text;nextInbox=DateTime.MinValue;tray.ShowBalloonTip(6000,"VakaVPN",text,System.Windows.Forms.ToolTipIcon.Warning);}
            }
            // Only reuse a prepared service. An automatic retry must never start a UAC prompt.
            if(state.Traffic?.Enabled!=true && Amnezia.PreparedEntryIndex(current)!=null && operation.Wait(0)){
                try {
                    if(targetOn && generation==intentGeneration){
                        attempts++;
                        await Task.Run(()=>Amnezia.SwitchPrepared(false));
                        if(targetOn && generation==intentGeneration)await StartServiceIfWanted(()=>Amnezia.SwitchPrepared(true));
                        ClientJournal.Record("Повторная попытка подключения VPN");
                    }
                }finally{operation.Release();}
            }
        }catch(Exception ex) when(ex is IOException or InvalidOperationException or System.ComponentModel.Win32Exception or System.Net.NetworkInformation.NetworkInformationException or System.Net.Sockets.SocketException or TaskCanceledException){
            ClientJournal.Record("Проверка соединения не завершена");
        }finally{
            if(failures>=2)nextProbe=DateTime.UtcNow.AddSeconds(Math.Min(30,Math.Max(2,attempts)*2));
            probeBusy=false; Draw();
        }
    }
}
