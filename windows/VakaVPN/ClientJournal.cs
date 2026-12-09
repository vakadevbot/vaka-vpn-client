namespace VakaVPN;

internal static class ClientJournal
{
    private static readonly object Gate = new();
    private static readonly string Folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "VakaVPN");
    private static readonly string Log = Path.Combine(Folder, "vpn-events.log");

    internal static string Read()
    {
        lock (Gate) {
            try { return File.Exists(Log) ? File.ReadAllText(Log) : ""; }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return ""; }
        }
    }

    // Only fixed event labels are accepted from call sites; no configuration or credentials.
    internal static void Record(string label)
    {
        lock (Gate) {
            try {
                Directory.CreateDirectory(Folder);
                var lines = Read().Split('\n', StringSplitOptions.RemoveEmptyEntries).TakeLast(511)
                    .Append($"{DateTime.UtcNow:O}  {label}");
                File.WriteAllText(Log+".tmp", string.Join("\n",lines)+"\n");
                File.Move(Log+".tmp", Log, true);
            } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        }
    }
}

internal sealed class JournalHandler() : DelegatingHandler(new HttpClientHandler {AllowAutoRedirect=false,UseCookies=false})
{
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage message,CancellationToken token){
        var uri=message.RequestUri;
        if(uri==null || !System.Text.RegularExpressions.Regex.IsMatch(uri.AbsolutePath,@"^/api/(portal/)?[a-zA-Z0-9/_-]{1,100}$"))
            return await base.SendAsync(message,token);
        var started=Stopwatch.StartNew();
        string result="ошибка сети";
        try {
            var reply=await base.SendAsync(message,token);
            result="HTTP "+(int)reply.StatusCode;
            if(reply.Headers.TryGetValues("X-Request-ID",out var values) && values.FirstOrDefault() is string id &&
                System.Text.RegularExpressions.Regex.IsMatch(id,@"^[A-Za-z0-9-]{1,64}$"))result+=" · ID "+id;
            return reply;
        } finally {ClientJournal.Record($"API · {message.Method} {uri.AbsolutePath} · {result} · {started.ElapsedMilliseconds} мс");}
    }
}
