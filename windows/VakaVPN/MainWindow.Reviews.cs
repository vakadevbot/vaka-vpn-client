using System.Windows;

namespace VakaVPN;

public partial class MainWindow
{
    private bool showingReview;
    private readonly HashSet<string> shownDecisions = new();
    private async Task ReviewDecisions(Identity identity, Panel.Workspace view)
    {
        if(showingReview || state.Device?.Challenge!=identity.Challenge)return;
        showingReview=true;
        try {
            foreach(var request in view.Decisions ?? []) {
                if(!request.Visible || state.Device?.Challenge!=identity.Challenge)continue;
                string path=$"reviews/{request.Id}/";
                if(!request.Notified){
                    if(shownDecisions.Add(identity.Challenge+path+"notified"))
                        tray.ShowBalloonTip(7000,request.Title,request.Details,System.Windows.Forms.ToolTipIcon.Info);
                    await Panel.WorkspaceAction(identity,path+"notified",new {});
                }
                if(request.Seen || !IsVisible || !IsActive || OwnedWindows.Count!=0 || state.Device?.Challenge!=identity.Challenge)continue;
                if(shownDecisions.Add(identity.Challenge+path+"seen")){
                    var dialog=new NoticeDialog(this,request.Title,request.Details,false);
                    if(request.Approved){dialog.Confirm.Content="Попробовать подключение";dialog.Later.Visibility=Visibility.Visible;}
                    bool tryIt=dialog.ShowDialog()==true && request.Approved;
                    if(tryIt) Dispatcher.BeginInvoke(new Action(async ()=>{
                        if(state.Device?.Challenge!=identity.Challenge)return;
                        OpenPage(1);
                        var connection=view.Connections?.FirstOrDefault(c=>c.Id==request.Connection && c.Selectable);
                        if(connection==null)return;
                        int beforeStop = stopVersion;
                        await ChooseConnection(view,connection);
                        if(beforeStop == stopVersion && profile?.Connection==connection.Id && !Amnezia.IsActive(Amnezia.Status()))await SetTunnelEnabled(true);
                    }));
                }
                await Panel.WorkspaceAction(identity,path+"seen",new {});
            }
        } catch(Exception ex) when(ex is HttpRequestException or TaskCanceledException or IOException or JsonException){}
        finally {showingReview=false;}
    }
}
