using System.Net.Http.Json;

namespace VakaVPN;

internal static class ClientFeedback
{
    private sealed record Pending(Guid Id,string Binding,string Path,JsonElement Body);
    private static readonly object Gate=new();
    private static readonly SemaphoreSlim Sending=new(1,1);
    private static readonly HttpClient Client=new(new JournalHandler())
        {Timeout=TimeSpan.FromSeconds(8), MaxResponseContentBufferSize=16384};
    private static readonly string Folder=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"VakaVPN");
    private static readonly string FileName=Path.Combine(Folder,"pending-feedback.json");
    private static List<Pending> Load() {
        try {return File.Exists(FileName)?JsonSerializer.Deserialize<List<Pending>>(File.ReadAllText(FileName))??[]:[];}
        catch(JsonException){return [];}
    }
    private static void Save(List<Pending> q){
        Directory.CreateDirectory(Folder);File.WriteAllText(FileName+".tmp",JsonSerializer.Serialize(q));File.Move(FileName+".tmp",FileName,true);
    }
    internal static async Task<JsonElement> Post(Identity d,string path,object body){
        using var request=new HttpRequestMessage(HttpMethod.Post,d.Origin+"/api/portal/mobile/"+path);
        request.Headers.Authorization=new("Bearer",d.Secret);request.Headers.Add("Origin",d.Origin);
        request.Content=JsonContent.Create(body);
        using var reply=await Client.SendAsync(request);
        reply.EnsureSuccessStatusCode();
        return await reply.Content.ReadFromJsonAsync<JsonElement>();
    }
    internal static void Enqueue(Identity d,string path,object data){
        try {
            lock(Gate){
                var q=Load();
                q.Add(new(Guid.NewGuid(),d.Challenge,path,JsonSerializer.SerializeToElement(data)));
                if(q.Count>128) q.RemoveAt(Math.Max(0,q.FindIndex(item=>item.Path=="throughput")));
                Save(q);
            }
        } catch(Exception ex) when(ex is IOException or UnauthorizedAccessException){return;}
        _=Flush(d);
    }
    internal static async Task Flush(Identity d){
        if(!await Sending.WaitAsync(0))return;
        try {
            while(true){
                Pending? item;lock(Gate){item=Load().FirstOrDefault();} if(item==null)return;
                if(item.Binding==d.Challenge){
                    try{await Post(d,item.Path,item.Body);}
                    catch(HttpRequestException ex) when(ex.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.Gone or HttpStatusCode.UnprocessableEntity){ }
                }
                lock(Gate){var q=Load();q.RemoveAll(x=>x.Id==item.Id);Save(q);}
            }
        }catch(Exception ex) when(ex is HttpRequestException or TaskCanceledException or IOException or UnauthorizedAccessException or JsonException){}
        finally {Sending.Release();}
    }
}
