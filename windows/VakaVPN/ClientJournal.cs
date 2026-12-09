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
