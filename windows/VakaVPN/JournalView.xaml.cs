using System.Globalization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace VakaVPN;

internal sealed class JournalEntry
{
    internal string Raw { get; }
    internal string Time { get; }
    internal string Category { get; }
    internal string[] Details { get; }
    public string Title { get; }
    public string Stamp { get; }
    public string Status { get; }
    public string Duration { get; }
    public bool Error { get; }

    internal JournalEntry(string raw)
    {
        Raw = raw;
        var record = raw.Split("  ", 2);
        var fields = record[^1].Split(" · ");
        Category = fields[0] == "API" ? "API" : "VPN";
        int key = fields.Length > 1 && fields[0] is ("API" or "VPN") ? 1 : 0;
        Title = fields[key];
        Details = fields[(key + 1)..];
        var timestamp = record.Length > 1 ? record[0] : "";
        var time = ClientJournal.LocalTime(timestamp, TimeZoneInfo.Local);
        Time = time is {} local ? local.ToString("G", CultureInfo.CurrentCulture) + " " + local.ToString("zzz") : timestamp;
        Stamp = (time.HasValue ? time.Value.ToString("G") + " · " : "") + Category;
        Duration = Details.FirstOrDefault(x => x.EndsWith(" мс")) ?? "";
        var first = Details.FirstOrDefault() ?? "";
        Status = first.StartsWith("ID ") || first == Duration ? "" : first;
        Error = System.Text.RegularExpressions.Regex.IsMatch(raw, "ошиб|не удалось|недоступ|HTTP [45][0-9]{2}", System.Text.RegularExpressions.RegexOptions.IgnoreCase);
    }
}

public partial class JournalView : UserControl
{
    private readonly JournalEntry[] entries;
    private readonly Action<JournalEntry> open;
    private readonly Action<string,string> remember;
    private string category;

    internal JournalView(string text, string query, string category, Action<string,string> remember, Action<JournalEntry> open)
    {
        InitializeComponent();
        this.open = open;
        this.remember = remember;
        this.category = category;
        entries = text.Split('\n', StringSplitOptions.RemoveEmptyEntries).Reverse().Select(s => new JournalEntry(s.TrimEnd('\r'))).ToArray();
        Search.Text = query;
        Search.TextChanged += (_,_) => Filter();
        foreach (string value in new[] {"Все", "VPN", "API", "Ошибки"}) {
            var chip = new Button { Content = value, Padding = new Thickness(3,6,3,6), Margin = new Thickness(1,0,1,0), FontSize = 12 };
            chip.Click += (_,_) => { this.category = value; Filter(); };
            Filters.Children.Add(chip);
        }
        Filter();
    }

    private void Filter()
    {
        string query = Search.Text.Trim();
        var result = entries.Where(e => (category == "Все" || category == e.Category || category == "Ошибки" && e.Error)
            && (e.Raw.Contains(query, StringComparison.OrdinalIgnoreCase) || e.Stamp.Contains(query, StringComparison.OrdinalIgnoreCase))).ToArray();
        Events.ItemsSource = result;
        Empty.Visibility = result.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        foreach (Button chip in Filters.Children)
            chip.Background = new SolidColorBrush(Equals(chip.Content, category) ? Color.FromRgb(73,57,82) : Color.FromRgb(27,25,34));
        remember(Search.Text, category);
    }

    private void OpenEvent(object sender, RoutedEventArgs args)
    {
        if (sender is Button { DataContext: JournalEntry entry }) open(entry);
    }
}
