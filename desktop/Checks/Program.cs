using System.Buffers.Binary;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using SBridge;

internal static class Program
{
    static int checks;
    static void Check(bool success, string label)
    {
        if (!success) throw new InvalidDataException(label);
        checks++;
    }

    [STAThread]
    static void Main(string[] args)
    {
        var root = Path.Combine(Path.GetTempPath(), "SBridge-" + Guid.NewGuid());
        Directory.CreateDirectory(root);
        try { Run(root, args); }
        finally { Directory.Delete(root, true); }
        Console.WriteLine($"{checks} checks passed");
    }

    static void Run(string root, string[] args)
    {
        JsonNode Fixture(string name) => JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, name)))!;
        var v = Fixture("protocol-v1.json");
        byte[] Bytes(string key) => Convert.FromHexString(v.Text(key));
        byte[][] keys = [Hello.Parse(v.Text("qr"))];
        var local = ECDiffieHellman.Create(new ECParameters {
            Curve = ECCurve.NamedCurves.nistP256, D = Bytes("clientPrivate"),
            Q = new ECPoint { X = Bytes("clientHello")[2..34], Y = Bytes("clientHello")[34..] }
        });
        using var hello = new Hello(local);
        Check(hello.Request(keys, false).SequenceEqual(Bytes("clientHello")), "client hello");
        Check(hello.Request(keys, true).Length == 82, "tagged hello");
        var accepted = hello.Accept(Bytes("androidHello"), [new byte[32], .. keys]);
        Check(accepted.Used == keys[0] && accepted.Next.SequenceEqual(Bytes("nextKey")), "rotation");
        using var wire = accepted.Wire;
        var frames = new Frames();
        var phone = new Phone { Peer = new Peer(10, "Android"), Keys = keys };
        var caps = JsonNode.Parse("""{"contacts":true,"texts":true,"call_history":true}""")!;
        Check(!MainWindow.AllowsAudio("listen", true), "reject microphone on listen-only route");
        Check(!MainWindow.AllowsAudio("none", false), "audio disabled on Sender");
        Check(MainWindow.AllowsAudio("two_way", true) && MainWindow.AllowsAudio("listen", false), "requested routes");
        using (var voice = new AudioPackets(Bytes("audioKey")))
        {
            var frame = Bytes("audioPayload");
            Check(voice.Seal(frame).SequenceEqual(Bytes("c2aAudio0")), "BLE microphone fixture");
            var corrupt = Bytes("a2cAudio1");
            corrupt[^1] ^= 1;
            Check(voice.Open(corrupt, out _) == null, "reject damaged audio");
            Check(voice.Open(Bytes("a2cAudio0"), out var lost)!.SequenceEqual(frame) && lost == 0, "BLE playback fixture");
            Check(voice.Open(Bytes("a2cAudio1"), out _)!.SequenceEqual(frame), "BLE playback sequence");
            Check(voice.Open(Bytes("a2cAudio0"), out _) == null, "ignore stale audio");
        }
        foreach (var limit in new[] { 28, 60, 96 })
        {
            using var codec = new VoiceCodec(limit);
            var pcm = new byte[1920];
            for (int n = 0; n < 960; n++) BinaryPrimitives.WriteInt16LittleEndian(pcm.AsSpan(n*2),
                (short)(8000*Math.Sin(2*Math.PI*440*n/48000)));
            var opus = codec.Encode(pcm);
            Check(opus.Length > 0 && opus.Length <= limit, "Opus fits negotiated packet");
            var decoded = codec.Decode(opus);
            Check(decoded.Length == pcm.Length && decoded.Any(b => b != 0), "PCM round trip");
            Check(codec.Decode([]).Length == pcm.Length, "conceal single frame");
        }
        var snapshot = new Snapshot("fixture-sync");
        foreach (var row in Fixture("protocol-scenario.json").AsArray())
        {
            var packet = Convert.FromHexString(row.Text("sealed"));
            var raw = Encoding.UTF8.GetBytes(row.Text("json"));
            if (row.Text("from") == "receiver") Check(wire.Seal(raw).SequenceEqual(packet), "receiver frame");
            else
            {
                var prefix = new byte[4];
                BinaryPrimitives.WriteInt32BigEndian(prefix, packet.Length);
                var count = 0;
                foreach (var chunk in prefix.Concat(packet).Chunk(3))
                    frames.Feed(chunk, data => { count++; Check(wire.Open(data).SequenceEqual(raw), "sender frame"); });
                Check(count == 1, "fragmentation");
                var message = JsonNode.Parse(raw)!.AsObject();
                if (message.Text("id") == snapshot.Id) snapshot.Apply(message, phone, caps);
            }
        }
        Check(phone.Messages.Count == 1 && phone.Contacts.Count == 1 && phone.Cursor == "1700000001000:1", "fixture sync");
        Check(Json.Number("۰۹۱۲-۳۴۵ ۶۷۸۹") == "09123456789" && Json.Number("dial 123") == "", "number");
        var partial = new Snapshot("page");
        partial.Apply(new JsonObject { ["type"]="sync_begin", ["id"]="page" }, phone, caps);
        partial.Apply(JsonNode.Parse("""{"type":"sms_deleted_batch","id":"page","ids":["fixture-sms"]}""")!.AsObject(), phone, caps);
        Check(phone.Messages.Count == 1, "no partial changes");
        var path = Path.Combine(root, "phone");
        var vault = new Vault(path);
        vault.Save(phone);
        Check(!Encoding.UTF8.GetString(File.ReadAllBytes(path)).Contains("Synthetic SMS"), "protected on disk");
        var loaded = vault.Load()!;
        Check(loaded.Messages.Count == 1 && loaded.Keys[0].SequenceEqual(keys[0]), "reload");
        loaded.Revoke(new JsonObject());
        Check(loaded.Messages.Count + loaded.Contacts.Count == 0 && loaded.Cursor == "0:0", "sharing revoked");
        vault.Clear();
        Check(vault.Load() == null, "forget");

        var app = new Application();
        var window = new MainWindow(path, false);
        void Render(string name)
        {
            var size = new Size(1080, 680);
            var view = (FrameworkElement)window.Content;
            view.Measure(size); view.Arrange(new Rect(size)); view.UpdateLayout();
            Check(view.ActualWidth >= size.Width, "window layout");
            if (args.Length != 1) return;
            var frame = new RenderTargetBitmap(1080,680,96,96,PixelFormats.Pbgra32);
            frame.Render(view);
            var png = new PngBitmapEncoder();
            png.Frames.Add(BitmapFrame.Create(frame));
            using var stream = File.Create(Path.Combine(args[0],name + ".png"));
            png.Save(stream);
        }
        if (window.Shell.FlowDirection == FlowDirection.RightToLeft)
            window.LanguageButton.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
        Check(window.VoiceChoice.IsChecked == false, "microphone opt-in");
        Render("pair");
        window.LanguageButton.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
        Render("pair-fa");
        vault.Save(phone);
        window = new MainWindow(path, false);
        Check(window.Shell.FlowDirection == FlowDirection.RightToLeft, "persist language");
        ((Button)window.Menu.Children[1]).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
        window.Records.SelectedIndex = 0;
        Check(window.Thread.Items.Count == 1 && !window.Send.IsEnabled, "offline messages");
        Render("messages");
        window.Receive(JsonNode.Parse("""{"type":"audio_start","id":"other","audio_session":1,"key":"invalid"}""")!.AsObject()).GetAwaiter().GetResult();
        Check(window.VoiceChoice.IsChecked == false && window.Live.Visibility != Visibility.Visible, "ignore unsolicited audio");
        void Receive(string json) => window.Receive(JsonNode.Parse(json)!.AsObject()).GetAwaiter().GetResult();
        Receive("""{"type":"ready"}""");
        Receive("""{"type":"capabilities","control":true,"send_sms":true,"texts":true,"contacts":true,"dial":true,"decline_ringing":true}""");
        window.Body.Text = "سلام";
        Check(window.Send.IsEnabled && window.Dial.IsEnabled, "authorized controls");
        window.Body.Text = new string('س', 513);
        Check(!window.Send.IsEnabled, "UTF-8 message limit");
        window.Body.Clear();
        Receive("""{"type":"sender_status","battery":81,"sim_routes":{"call_selection_required":true,"lines":[{"id":7,"label":"SIM 1","calls":true}]}}""");
        Check(!window.Dial.IsEnabled, "SIM selection required");
        window.Sim.SelectedIndex = 1;
        Check(window.Dial.IsEnabled, "voice SIM selected");
        Receive("""{"type":"call","id":"a17518b2-9fb5-47cc-a1f7-690fc7ef63f5","state":"active","call_control":false}""");
        Check(window.Live.Visibility == Visibility.Visible && !window.Dial.IsEnabled &&
            ((WrapPanel)window.CallTools.Children[0]).Children.Count == 1, "other receiver owns the call");
        Receive("""{"type":"call","id":"a17518b2-9fb5-47cc-a1f7-690fc7ef63f5","state":"ended"}""");
        Check(window.Live.Visibility == Visibility.Collapsed && window.Dial.IsEnabled, "call ended");
        Receive("""{"type":"sms","id":"sample","address":"12345","direction":"in","body":"hello","read":false,"date":1700000000000}""");
        Check(window.Records.Items.Count == 2 && vault.Load()!.Messages.Count == 2, "live message persisted");
        window.Receive(new JsonObject { ["type"]="capabilities", ["texts"]=false, ["contacts"]=false }).GetAwaiter().GetResult();
        Check(window.Records.Items.Count == 0 && vault.Load()!.Messages.Count == 0, "clear revoked inbox");
        Check(window.Number.Text == "" && window.Thread.Items.Count == 0, "clear revoked phone number");
        window.Receive(JsonNode.Parse("""{"type":"unpair","id":"invalid"}""")!.AsObject()).GetAwaiter().GetResult();
        Check(vault.Load() != null, "ignore invalid unpair");
        window.Receive(new JsonObject { ["type"]="unpair", ["id"]=Json.Id() }).GetAwaiter().GetResult();
        Check(vault.Load() == null && window.Pair.Visibility == Visibility.Visible, "remote unpair");
        app.Shutdown();
    }
}
