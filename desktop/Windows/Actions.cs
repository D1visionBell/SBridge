using System.Text;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;

namespace SBridge;

public partial class MainWindow
{
    sealed record Row(string Title, string Detail, string Address);
    sealed record Bubble(string Body, string Caption, Entry Sms);
    sealed record Line(int? Id, string Name, bool Calls)
    {
        public override string ToString() => Name;
    }

    bool CanSync => caps.Flag("texts") || caps.Flag("contacts") || caps.Flag("call_history");
    JsonNode? routes;
    bool Matches(string value) => value.Contains(Search.Text.Trim(), StringComparison.CurrentCultureIgnoreCase);

    void Rows()
    {
        if (!IsInitialized) return;
        var rows = new List<Row>();
        if (phone != null && page != 0)
        {
            var names = phone.Contacts.Values.SelectMany(c => c.Numbers.Select(n => (Number: n, c.Name)))
                .GroupBy(n => n.Number).ToDictionary(g => g.Key, g => g.First().Name);
            string Name(string n) => names.GetValueOrDefault(n, n == "" ? T("Unknown","ناشناس") : n);
            if (page == 1)
            {
                foreach (var group in phone.Messages.Values.OrderByDescending(m => m.Date).GroupBy(m => m.Address))
                {
                    if (!Matches(group.Key) && !Matches(Name(group.Key)) && !group.Any(m => Matches(m.Body))) continue;
                    var count = group.Count(m => !m.Read && m.Direction == "in");
                    rows.Add(new(Name(group.Key) + (count > 0 ? $"  ({count})" : ""),
                        group.First().Body.ReplaceLineEndings(" "), group.Key));
                }
            }
            if (page == 2)
                foreach (var c in phone.Contacts.Values.OrderBy(c => c.Name))
                    foreach (var n in c.Numbers.Where(n => Matches(c.Name) || Matches(n)))
                        rows.Add(new(c.Name, n, n));
            if (page == 3)
                foreach (var call in phone.Calls.Values.OrderByDescending(c => c.Date))
                {
                    if (!Matches(call.Address) && !Matches(Name(call.Address))) continue;
                    var label = call.Body switch {
                        "missed" => T("Missed","بی‌پاسخ"), "rejected" => T("Declined","ردشده"),
                        "blocked" => T("Blocked","مسدودشده"),
                        _ => call.Direction == "in" ? T("Incoming","ورودی") : T("Outgoing","خروجی")
                    };
                    rows.Add(new(Name(call.Address), label + " · " + call.Time, call.Address));
                }
        }
        Records.ItemsSource = rows;
        Conversation();
    }

    void RecordSelected(object sender, SelectionChangedEventArgs e)
    {
        if (Records.SelectedItem is Row row) Number.Text = row.Address;
    }

    void Conversation()
    {
        if (!IsInitialized) return;
        var number = Number.Text.Trim();
        var messages = phone?.Messages.Values.Where(m => m.Address == number).OrderBy(m => m.Date)
            .Select(m => new Bubble(m.Body, (m.Direction == "out" ? T("You","شما") : m.Read ?
                T("Received","دریافتی") : T("Unread","خوانده‌نشده")) + " · " + m.Time +
                (m.Delivered is bool delivered ? delivered ? T(" · Delivered"," · تحویل شد") :
                T(" · Not delivered"," · تحویل نشد") : ""), m)).ToList();
        Thread.ItemsSource = messages;
        if (messages?.Count > 0) Thread.ScrollIntoView(messages[^1]);
        EmptyThread.Text = messages?.Count > 0 ? "" : phone == null ?
            T("Pair a phone from Connection first.","ابتدا از قسمت اتصال یک گوشی را متصل کنید.") :
            number.Length > 0 ? T("No messages for this number.","پیامی برای این شماره نیست.") :
            T("Choose an item or enter a phone number.","یک مورد را انتخاب کنید یا شماره‌ای بنویسید.");
        Controls();
    }

    void NumberChanged(object sender, TextChangedEventArgs e) => Conversation();
    void BodyChanged(object sender, TextChangedEventArgs e) => Controls();
    void MessageSelected(object sender, SelectionChangedEventArgs e) => Controls();
    void SearchChanged(object sender, TextChangedEventArgs e) => Rows();

    async Task Transmit(object command)
    {
        if (!ready || link == null) return;
        try { await link.Send(command); }
        catch { Say(T("Command not confirmed. Check your phone.","فرمان تأیید نشد. گوشی را بررسی کنید.")); }
    }

    async Task RequestSync()
    {
        if (!ready || phone == null || !CanSync) return;
        if (stage != null) { again = true; return; }
        stage = new Snapshot(Json.Id());
        Controls();
        var request = new JsonObject { ["type"] = "sync", ["id"] = stage.Id, ["watch"] = true };
        if (caps.Flag("incremental_sync"))
        {
            request["smsCursor"] = phone.Cursor;
            if (caps["sms_workflow"]?.GetValue<int>() == 1) request["smsWorkflow"] = 1;
            if (phone.ContactsVersion != null) request["contactsVersion"] = phone.ContactsVersion;
        }
        if (caps.Flag("call_history"))
        {
            request["callHistory"] = true;
            request["callHistoryLimit"] = 500;
            if (phone.CallsVersion != null) request["callHistoryVersion"] = phone.CallsVersion;
        }
        await Transmit(request);
    }

    async void Refresh(object sender, RoutedEventArgs e) => await RequestSync();

    void UpdateRoutes(JsonNode? value)
    {
        routes = value;
        var selected = (Sim.SelectedItem as Line)?.Id;
        Sim.Items.Clear();
        Sim.Items.Add(new Line(null, T("Default SIM","پیش‌فرض"), true));
        if (value != null)
            foreach (var line in value.Rows("lines").Take(8))
                Sim.Items.Add(new Line(line["id"]?.GetValue<int>(), line.Text("label"), line.Flag("calls")));
        Sim.SelectedItem = Sim.Items.OfType<Line>().FirstOrDefault(l => l.Id == selected) ?? Sim.Items[0];
        Sim.Visibility = ShowIf(Sim.Items.Count > 1);
    }

    internal async Task Receive(JsonObject j)
    {
        if (phone == null) return;
        var type = j.Text("type");
        var id = j.Text("id");
        switch (type)
        {
            case "ready":
                ready = true; retry = false; Say(T("Phone connected.","گوشی متصل شد.")); break;
            case "ping": await Transmit(new { type = "pong", id }); return;
            case "unpair" when Guid.TryParseExact(id, "D", out _):
                connecting?.Cancel();
                try
                {
                    Clear();
                    if (link != null) await link.Send(new { type = "unpair_ack", id });
                }
                finally { Disconnect(); }
                return;
            case "capabilities":
                var changed = new[] { "texts", "contacts", "call_history" }.Any(k => caps[k] == null || caps.Flag(k) != j.Flag(k));
                if (new[] { "texts", "contacts", "call_history" }.Any(k => caps.Flag(k) && !j.Flag(k)))
                {
                    Number.Clear();
                    Search.Clear();
                }
                caps = j;
                if (!caps.Flag("control") || !caps.Flag("audio_route_v2") ||
                    !AllowsAudio(caps.Text("audio"), voice?.Uplink == true))
                {
                    StopVoice();
                    voiceRequest = null;
                }
                if (changed)
                {
                    phone.Revoke(caps);
                    if (!caps.Flag("texts")) pending.Clear();
                    if (phone.Messages.Count + phone.Contacts.Count + phone.Calls.Count == 0) Number.Clear();
                    stage = null;
                    Save();
                    await RequestSync();
                }
                DrawCalls();
                break;
            case "audio_start": OfferVoice(id, j); return;
            case "audio_active":
                if (voice is { } current && current.Id == id && j["audio_session"]?.GetValue<int>() == current.Session &&
                    j["ready_id"]?.GetValue<int>() == 1 && j.Text("mode") is "normal" or "redirect" &&
                    CanUseVoice(id) && voiceReady)
                {
                    current.Activate(); DrawCalls();
                }
                break;
            case "audio_retry": case "audio_stop":
                if (voice?.Id == id && (j["audio_session"] == null || j["audio_session"]!.GetValue<int>() == voice.Session))
                {
                    StopVoice(); DrawCalls();
                    if (type == "audio_stop") Say(T("PC audio stopped. Check the phone.","صدای رایانه متوقف شد. گوشی را بررسی کنید."));
                }
                break;
            case "sender_status":
                battery = j["battery"] is JsonValue b ? b.GetValue<int>() + "%" : "";
                UpdateRoutes(j["sim_routes"]); break;
            case "sync_changed": await RequestSync(); break;
            case "sync_begin": case "sms_batch": case "contacts_batch": case "calls_batch":
            case "sms_deleted_batch": case "sms_unread_batch": case "sync_end":
                if (stage?.Apply(j, phone, caps) == true)
                {
                    stage = null;
                    Save();
                    if (j.Flag("moreSMS")) await RequestSync();
                    else if (again) { again = false; await RequestSync(); }
                    else Say(T("Up to date","به‌روز شد") + "   ·   " + DateTime.Now.ToShortTimeString());
                }
                break;
            case "sms" when caps.Flag("texts"):
            case "sms_delivery" when caps.Flag("texts"):
                if (type == "sms") { phone.Update(Entry.From(j)); stage?.Live(id); }
                else
                {
                    var target = j["message_id"]?.GetValue<string>() ?? "sent:" + id;
                    if (phone.Messages.TryGetValue(target, out var item))
                    {
                        phone.Update(item with { Delivered = j.Flag("delivered") });
                        stage?.Live(target);
                    }
                }
                Save(); break;
            case "sms_result":
                if (pending.Remove(id, out var sent))
                {
                    if (j.Flag("sent"))
                    {
                        if (Body.Text == sent.Sms.Body) Body.Clear();
                        if (caps.Flag("texts"))
                        {
                            var key = j["message_id"]?.GetValue<string>() ?? "sent:" + id;
                            phone.Messages.TryAdd(key, sent.Sms with { Id = key });
                            Save();
                        }
                        Say(T("SMS sent.","پیامک ارسال شد."));
                    }
                    else Say(T("The phone could not send the SMS.","گوشی نتوانست پیامک را ارسال کند."));
                }
                break;
            case "sms_delete_result": case "sms_read_result":
                if (pending.Remove(id, out var edit))
                {
                    if (j["applied"]?.AsArray().Any(n => n?.GetValue<string>() == edit.Sms.Id) == true)
                    {
                        if (edit.Action == "delete") phone.Messages.Remove(edit.Sms.Id);
                        else if (phone.Messages.TryGetValue(edit.Sms.Id, out var old))
                            phone.Update(old with { Read = !edit.Sms.Read });
                        stage?.Live(edit.Sms.Id);
                        Save();
                        Say(T("Change confirmed.","تغییر تأیید شد."));
                    }
                    else Say(T("No change confirmed.","تغییری تأیید نشد."));
                }
                break;
            case "call" when !j.Flag("simulated") && Guid.TryParseExact(id, "D", out _):
                if (j.Text("state") == "ended")
                {
                    if (voiceRequest == id) { voiceRequest = null; pendingOffer = null; }
                    if (voice?.Id == id) StopVoice();
                    calls.Remove(id); await RequestSync();
                }
                else if (j.Text("state") is "active" or "held" or "dialing" or "ringing")
                {
                    if (j.Text("state") == "ringing" && !calls.ContainsKey(id)) System.Media.SystemSounds.Exclamation.Play();
                    calls[id] = j;
                    if (voice?.Id == id && !CanUseVoice(id)) StopVoice();
                    if (pendingOffer?.Text("id") == id && CanUseVoice(id)) OfferVoice(id, pendingOffer);
                }
                DrawCalls(); break;
            case "error": case "call_error":
                if (stage?.Id == id) stage = null;
                if (type == "call_error" && id == voiceRequest && voice == null) voiceRequest = null;
                pending.Remove(id);
                Say(j.Text("message")); break;
        }
        Controls();
    }

    void Save()
    {
        if (phone != null) vault.Save(phone);
        Rows();
    }

    async Task Compose(string type)
    {
        var address = Json.Number(Number.Text);
        if (!ready || address == "" || type == "call_dial" && !Dial.IsEnabled) return;
        var id = Json.Id();
        var request = new JsonObject { ["type"] = type, ["address"] = address, ["id"] = id };
        if (Sim.SelectedItem is Line { Id: int line }) request["sim"] = line;
        if (type == "sms_send")
        {
            if (!Send.IsEnabled) return;
            request["body"] = Body.Text;
            pending[id] = (new Entry(id, address, Body.Text, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), "out"), "send");
            expires = DateTime.UtcNow.AddSeconds(50);
            Say(T("Waiting for the phone…","در انتظار تأیید گوشی…")); Controls();
        }
        if (type == "call_dial") RequestVoice(id);
        await Transmit(request);
    }

    async void DialClicked(object sender, RoutedEventArgs e)
    {
        var number = Json.Number(Number.Text);
        var line = Sim.SelectedItem;
        if (MessageBox.Show(this,T("Call from the Sender?","تماس از طریق فرستنده؟") + "\n" + number,
            "SBridge", MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) == MessageBoxResult.Yes &&
            number == Json.Number(Number.Text) && Equals(line, Sim.SelectedItem))
            await Compose("call_dial");
    }

    async void SendClicked(object sender, RoutedEventArgs e) => await Compose("sms_send");
    async void ReadClicked(object sender, RoutedEventArgs e) => await Edit(false);
    async void DeleteClicked(object sender, RoutedEventArgs e) => await Edit(true);
    async Task Edit(bool delete)
    {
        if (Thread.SelectedItem is not Bubble bubble || pending.Count != 0) return;
        var item = bubble.Sms;
        if (delete && MessageBox.Show(this,T("Delete this SMS from the phone as well?",
            "این پیامک از گوشی هم حذف شود؟"), "SBridge", MessageBoxButton.YesNo, MessageBoxImage.Warning,
            MessageBoxResult.No) != MessageBoxResult.Yes) return;
        var id = Json.Id();
        if (!ready || phone == null || phone.Messages.GetValueOrDefault(item.Id) != item ||
            !(delete ? Delete : Read).IsEnabled) return;
        pending[id] = (item, delete ? "delete" : "read");
        expires = DateTime.UtcNow.AddSeconds(40);
        Controls();
        await Transmit(new { type = delete ? "sms_delete" : "sms_read", id, read = !item.Read,
            items = new[] { new { id = item.Id, row = item.Row } } });
    }

    void DrawCalls()
    {
        UpdateAudioLabel();
        CallTools.Children.Clear();
        Live.Visibility = ShowIf(calls.Count != 0);
        foreach (var (id, call) in calls)
        {
            var state = call.Text("state");
            var title = state switch { "ringing" => T("Incoming","تماس ورودی"), "held" => T("On hold","پشت خط"),
                "dialing" => T("Dialing","شماره‌گیری"), _ => T("In call","در حال مکالمه") };
            var bar = new WrapPanel();
            CallTools.Children.Add(bar);
            bar.Children.Add(new TextBlock { Text = title + "   " + call.Text("address"), FontWeight = FontWeights.SemiBold,
                VerticalAlignment = VerticalAlignment.Center, Margin = new(0,0,14,0) });
            void Action(string text, string type, string? action = null)
            {
                var button = new Button { Content = text, Padding = new(10,6,10,6) };
                button.Click += async (_, _) =>
                {
                    if (!ready || calls.GetValueOrDefault(id) != call || !caps.Flag("control")) return;
                    if (type == "call_answer" || action == "take") RequestVoice(id);
                    if (type == "call_end" && voice?.Id == id) StopVoice();
                    await Transmit(new { type, id, action, digit = type == "call_dtmf" ? text : null });
                };
                bar.Children.Add(button);
            }
            if (voice?.Id == id) DrawVoice(bar, voice);
            if (!caps.Flag("control")) continue;
            if (call.Flag("take") && caps.Flag("take_call")) Action(T("Take","تحویل"), "call_control", "take");
            if (call["call_control"]?.GetValue<bool>() == false || call.Text("owner") == "other") continue;
            if (state == "ringing") Action(T("Answer","پاسخ"), "call_answer");
            if (caps.Flag("call_controls") && call.Flag("hold"))
                Action(state == "held" ? T("Resume","ادامه") : T("Hold","انتظار"),"call_control",state == "held" ? "resume" : "hold");
            if (caps.Flag("end_call") || state == "ringing" && caps.Flag("decline_ringing"))
                Action(state == "ringing" ? T("Decline","رد تماس") : T("End","قطع"),
                    state == "ringing" && caps.Flag("decline_ringing") ? "call_decline" : "call_end");
            if (call.Flag("managed") && state == "active" && caps.Flag("call_controls"))
                foreach (var digit in "123456789*0#") Action(digit.ToString(), "call_dtmf");
        }
    }
}
