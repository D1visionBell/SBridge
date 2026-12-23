using System.IO;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace SBridge;

internal static class Json
{
    internal static string Text(this JsonNode? j, string key) => j?[key]?.GetValue<string>() ?? "";
    internal static bool Flag(this JsonNode? j, string key) => j?[key]?.GetValue<bool>() == true;
    internal static IEnumerable<JsonNode> Rows(this JsonNode j, string key = "items") =>
        j[key]?.AsArray().OfType<JsonObject>() ?? Enumerable.Empty<JsonNode>();
    internal static string Id() => Guid.NewGuid().ToString();
    internal static string Number(string value)
    {
        var normalized = string.Concat(value.Trim().Select(c => c switch {
            >= '۰' and <= '۹' => (char)('0' + c - '۰'),
            >= '٠' and <= '٩' => (char)('0' + c - '٠'),
            _ => c
        }).Where(c => !" ()-.".Contains(c)));
        return System.Text.RegularExpressions.Regex.IsMatch(normalized, @"\A\+?[0-9]{1,32}\z") ? normalized : "";
    }
}

internal record Person(string Id, string Name, string[] Numbers);
internal record Entry(string Id, string Address, string Body, long Date, string Direction,
    long? Row = null, bool Read = true, bool? Delivered = null)
{
    public string Time => DateTimeOffset.FromUnixTimeMilliseconds(Math.Clamp(Date, 0, 4102444800000))
        .ToLocalTime().ToString("g");

    internal static Entry From(JsonNode j, bool call = false)
    {
        var id = j.Text("id");
        if (id.Length is 0 or > 128) throw new InvalidDataException();
        var body = call ? (j.Flag("missed") ? "missed" : j.Text("disposition")) : j.Text("body");
        return new(id, j.Text("address"), body, j["date"]?.GetValue<long>() ?? 0, j.Text("direction"),
            j["row"]?.GetValue<long>(), j["read"]?.GetValue<bool>() ?? true, j["delivered"]?.GetValue<bool>());
    }
}

internal sealed class Phone
{
    public required Peer Peer { get; set; }
    public required byte[][] Keys { get; set; }
    public Dictionary<string, Entry> Messages { get; set; } = new();
    public Dictionary<string, Entry> Calls { get; set; } = new();
    public Dictionary<string, Person> Contacts { get; set; } = new();
    public string Cursor { get; set; } = "0:0";
    public string? ContactsVersion { get; set; }
    public string? CallsVersion { get; set; }

    internal void Update(Entry value)
    {
        if (Messages.TryGetValue(value.Id, out var old))
            value = value with { Row = value.Row ?? old.Row, Delivered = value.Delivered ?? old.Delivered };
        Messages[value.Id] = value;
    }

    internal void Revoke(JsonNode caps)
    {
        if (!caps.Flag("texts")) { Messages.Clear(); Cursor = "0:0"; }
        if (!caps.Flag("contacts")) { Contacts.Clear(); ContactsVersion = null; }
        if (!caps.Flag("call_history")) { Calls.Clear(); CallsVersion = null; }
    }
}

// One profile per Windows account. Persist the credential and snapshot together, atomically.
internal sealed class Vault(string path)
{
    public Phone? Load()
    {
        if (!File.Exists(path)) return null;
        var bytes = ProtectedData.Unprotect(File.ReadAllBytes(path), null, DataProtectionScope.CurrentUser);
        try { return JsonSerializer.Deserialize<Phone>(bytes) ?? throw new InvalidDataException(); }
        finally { CryptographicOperations.ZeroMemory(bytes); }
    }

    public void Save(Phone phone)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(phone);
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            var encrypted = ProtectedData.Protect(bytes, null, DataProtectionScope.CurrentUser);
            using (var stream = new FileStream(path + ".tmp", FileMode.Create, FileAccess.Write, FileShare.None))
            {
                stream.Write(encrypted);
                stream.Flush(true);
            }
            File.Move(path + ".tmp", path, true);
        }
        finally { CryptographicOperations.ZeroMemory(bytes); }
    }

    public void Clear()
    {
        File.Delete(path + ".tmp");
        File.Delete(path);
    }
}

// A disconnected or incomplete page never replaces the last committed snapshot.
internal sealed class Snapshot(string id)
{
    public string Id => id;
    public DateTime Deadline { get; private set; } = DateTime.UtcNow.AddSeconds(75);
    readonly List<Entry> messages = [], calls = [];
    readonly List<Person> contacts = [];
    readonly HashSet<string> deleted = [];
    readonly HashSet<long> unread = [];
    readonly HashSet<string> live = [];
    bool begun;
    public void Live(string key) => live.Add(key);

    static (long, long) Cursor(string value)
    {
        var parts = value.Split(':');
        if (parts.Length != 2 || !long.TryParse(parts[0], out var date) || date < 0 ||
            !long.TryParse(parts[1], out var row) || row < 0) throw new InvalidDataException();
        return (date, row);
    }

    public bool Apply(JsonObject j, Phone phone, JsonNode caps)
    {
        if (j.Text("id") != id) return false;
        Deadline = DateTime.UtcNow.AddSeconds(75);
        var type = j.Text("type");
        if (!begun && type != "sync_begin") throw new InvalidDataException();
        switch (type)
        {
            case "sync_begin" when !begun: begun = true; break;
            case "sms_batch":
                foreach (var item in j.Rows()) messages.Add(Entry.From(item));
                break;
            case "contacts_batch":
                foreach (var item in j.Rows())
                {
                    var numbers = item["numbers"]!.AsArray().Select(n => n!.GetValue<string>()).Take(32).ToArray();
                    contacts.Add(new(item.Text("id"), item.Text("name"), numbers));
                }
                break;
            case "calls_batch":
                foreach (var item in j.Rows()) calls.Add(Entry.From(item, true));
                break;
            case "sms_deleted_batch":
                foreach (var value in j["ids"]!.AsArray()) deleted.Add(value!.GetValue<string>());
                break;
            case "sms_unread_batch":
                foreach (var value in j["rows"]!.AsArray()) unread.Add(value!.GetValue<long>());
                break;
            case "sync_end":
                var more = j.Flag("moreSMS");
                var cursor = j.Text("smsCursor");
                if (more && (cursor.Length == 0 || messages.Count == 0)) throw new InvalidDataException();
                if (cursor.Length > 0 && Cursor(cursor).CompareTo(Cursor(phone.Cursor)) < (more ? 1 : 0))
                    throw new InvalidDataException();
                var floor = j.Text("smsReadFloor");
                if ((floor.Length == 0) != (j.Text("smsReadCeiling").Length == 0)) throw new InvalidDataException();
                var low = floor == "" ? default : Cursor(floor);
                var high = floor == "" ? default : Cursor(j.Text("smsReadCeiling"));
                if (low.CompareTo(high) > 0 || more && floor.Length > 0) throw new InvalidDataException();
                if (caps.Flag("texts"))
                {
                    foreach (var entry in messages)
                        if (!live.Contains(entry.Id)) phone.Update(entry);
                    foreach (var key in deleted) phone.Messages.Remove(key);
                    if (cursor.Length > 0) phone.Cursor = cursor;
                    if (floor != "")
                        foreach (var item in phone.Messages.Values.ToArray())
                            if (!live.Contains(item.Id) && item.Direction == "in" && item.Row is long row && (item.Date, row).CompareTo(low) >= 0 &&
                                (item.Date, row).CompareTo(high) <= 0)
                                phone.Messages[item.Id] = item with { Read = !unread.Contains(row) };
                    if (phone.Messages.Count > 5000)
                        phone.Messages = phone.Messages.Values.OrderByDescending(m => m.Date).Take(5000).ToDictionary(m => m.Id);
                }
                if (caps.Flag("contacts") && (j["contactsVersion"] != null || contacts.Count != 0))
                {
                    phone.Contacts = contacts.DistinctBy(c => c.Id).ToDictionary(c => c.Id);
                    phone.ContactsVersion = j["contactsVersion"]?.GetValue<string>();
                }
                if (caps.Flag("call_history") && j["callHistoryVersion"] != null)
                {
                    phone.Calls = calls.DistinctBy(c => c.Id).ToDictionary(c => c.Id);
                    phone.CallsVersion = j.Text("callHistoryVersion");
                }
                return true;
            default: throw new InvalidDataException();
        }
        if (contacts.Count > 5000 || messages.Count > 100 || calls.Count > 500 ||
            deleted.Count > 5000 || unread.Count > 5000) throw new InvalidDataException();
        return false;
    }
}
