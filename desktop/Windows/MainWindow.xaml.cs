using System.Globalization;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Microsoft.Win32;

namespace SBridge;

public partial class MainWindow : Window
{
    readonly Vault vault;
    readonly string languagePath;
    readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromSeconds(1) };
    Phone? phone;
    BluetoothLink? link;
    CancellationTokenSource? connecting, discovering;
    Snapshot? stage;
    JsonObject caps = new();
    readonly Dictionary<string, JsonObject> calls = [];
    readonly Dictionary<string, (Entry Sms, string Action)> pending = [];
    bool ready, again, broken, retry, fa = CultureInfo.CurrentUICulture.TwoLetterISOLanguageName == "fa";
    int page;
    string battery = "";
    DateTime expires;
    string T(string en, string ir) => fa ? ir : en;
    static Visibility ShowIf(bool ok) => ok ? Visibility.Visible : Visibility.Collapsed;
    static void Label(DependencyObject item, string title) => AutomationProperties.SetName(item, title);

    public MainWindow() : this(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "SBridge", "receiver.dat"), true) { }

    internal MainWindow(string path, bool start)
    {
        vault = new(path);
        languagePath = Path.Combine(Path.GetDirectoryName(path)!, "language.txt");
        try { if (File.Exists(languagePath)) fa = File.ReadAllText(languagePath) == "fa"; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
        InitializeComponent();
        try { phone = vault.Load(); }
        catch { broken = true; }
        timer.Tick += (_, _) =>
        {
            if (stage?.Deadline < DateTime.UtcNow) { link?.Cancel(); stage = null; }
            if (pending.Count > 0 && expires < DateTime.UtcNow)
            {
                pending.Clear();
                Say(T("No confirmation. Check the phone before trying again.", "تأیید نرسید. قبل از تلاش دوباره گوشی را بررسی کنید."));
                Controls();
            }
        };
        Closing += (_, _) => { timer.Stop(); Disconnect(); };
        Sim.SelectionChanged += (_, _) => Controls();
        Localize();
        if (start)
        {
            timer.Start();
            if (phone != null) Loaded += async (_, _) => await Join(phone.Peer);
        }
    }

    void ToggleLanguage(object sender, RoutedEventArgs e)
    {
        fa = !fa;
        Localize();
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(languagePath)!);
            File.WriteAllText(languagePath, fa ? "fa" : "en");
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            Say(T("Language changed for this session only.","زبان فقط برای این بار تغییر کرد."));
        }
    }

    void Localize()
    {
        Shell.FlowDirection = fa ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        FontFamily = new FontFamily(fa ? "Tahoma" : "Segoe UI");
        LanguageButton.Content = fa ? "English" : "فارسی";
        Menu.Children.Clear();
        var labels = new[] { T("Connection","اتصال"), T("Messages","پیام‌ها"), T("Contacts","مخاطبان"), T("Calls","تماس‌ها") };
        var icons = new[] { "\uE8EA", "\uE8BD", "\uE716", "\uE717" };
        for (int k = 0; k < labels.Length; k++)
        {
            var index = k;
            var content = new StackPanel { Orientation = Orientation.Horizontal };
            content.Children.Add(new TextBlock { FontFamily = new("Segoe MDL2 Assets"), FontSize = 17,
                Text = icons[k], VerticalAlignment = VerticalAlignment.Center });
            content.Children.Add(new TextBlock { Text = labels[k], Margin = new(12,0,12,0) });
            var button = new Button { Style = (Style)FindResource("nav"), Content = content };
            Label(button, labels[k]);
            button.Click += (_, _) => Navigate(index);
            Menu.Children.Add(button);
        }
        ScanTitle.Text = T("1   Find your phone","۱   پیدا کردن گوشی");
        ScanHelp.Text = T("Turn on Bluetooth on both devices. Open SBridge Sender on the Android phone with your SIM.",
            "بلوتوث هر دو دستگاه را روشن کنید. برنامهٔ فرستنده را روی گوشی اندرویدی سیم‌کارت‌دار باز کنید.");
        Scan.Content = T("Scan for phones","جست‌وجوی گوشی‌ها");
        ScanHint.Text = T("Nearby Senders will appear here.","فرستنده‌های نزدیک اینجا نمایش داده می‌شوند.");
        OpenQr.Content = T("Open a QR image…","انتخاب تصویر کد QR…");
        KeyLabel.Text = T("Or paste the pairing key","یا کلید اتصال را جای‌گذاری کنید");
        VoiceLabel.Text = T("Use PC speakers and microphone for calls (preview)",
            "استفاده از بلندگو و میکروفون رایانه برای تماس (آزمایشی)");
        Label(VoiceChoice, VoiceLabel.Text);
        Privacy.Text = T("Choose audio before connecting. Pairing and synced data are protected by your Windows account.",
            "قبل از اتصال مسیر صدا را انتخاب کنید. کلید و داده‌ها با حساب ویندوز شما محافظت می‌شوند.");
        RefreshLabels();
        RecipientLabel.Text = T("Phone number","شماره تلفن");
        Dial.Content = T("Call","تماس");
        UpdateAudioLabel();
        Send.Content = T("Send SMS","ارسال پیامک");
        Delete.Content = T("Delete","حذف");
        Label(Number, RecipientLabel.Text); Label(Secret, KeyLabel.Text);
        Label(Devices, ScanTitle.Text); Label(Sim, T("SIM line","سیم‌کارت"));
        Label(Body, T("Message","متن پیام")); Label(Thread,T("Conversation","گفتگو"));
        Label(Search, T("Search names, numbers or messages","جست‌وجوی نام، شماره یا پیام"));
        SearchLabel.Text = AutomationProperties.GetName(Search);
        MessageLabel.Text = AutomationProperties.GetName(Body);
        UpdateRoutes(routes);
        Say("");
        Navigate(page);
    }

    void RefreshLabels()
    {
        PairTitle.Text = broken ? T("Storage unavailable","خطای دسترسی به داده‌ها") :
            phone == null ? T("2   Pair securely","۲   اتصال امن") : phone.Peer.Name;
        PairHelp.Text = broken ? T("Cannot read this Windows profile. Forget to clear it and pair again.",
            "خواندن اطلاعات ممکن نیست. برای اتصال دوباره ابتدا اطلاعات ذخیره‌شده را پاک کنید.") :
            phone == null ? T("Choose your phone. Open its pairing QR code and select the image or enter its xcall:v1: key.",
            "گوشی را انتخاب کنید. کد QR اتصال را در فرستنده باز کنید و تصویر یا کلید آن را وارد کنید.") :
            T("Your pairing is saved. If the Bluetooth address changes, rescan and choose the same phone.",
            "اتصال ذخیره شده است. اگر نشانی بلوتوث تغییر کرد، دوباره جست‌وجو و همان گوشی را انتخاب کنید.");
        NewKey.Visibility = ShowIf(phone == null && !broken);
        Forget.Visibility = ShowIf(phone != null || broken);
        Forget.Content = T("Forget","فراموش کردن");
    }

    void Navigate(int index)
    {
        page = index;
        for (int k = 0; k < Menu.Children.Count; k++)
            ((Button)Menu.Children[k]).Tag = k == page ? "Active" : "";
        Heading.Text = AutomationProperties.GetName(Menu.Children[page]);
        Label(Records, Heading.Text);
        Pair.Visibility = ShowIf(page == 0);
        DataPanel.Visibility = ShowIf(page != 0);
        Search.Text = "";
        Rows();
        DrawCalls();
        Controls();
    }

    void Say(string text) => Notice.Text = text;

    void Controls()
    {
        if (!IsInitialized) return;
        var busy = connecting != null;
        var scanning = discovering != null;
        DeviceStatus.Text = string.Join("   ·   ", new[] { phone?.Peer.Name,
            ready ? T("Connected","متصل") : busy ? (retry ? T("Reconnecting…","اتصال مجدد…") :
            T("Connecting…","در حال اتصال…")) : T("Disconnected","قطع اتصال"), battery }.Where(x => !string.IsNullOrEmpty(x)));
        SideStatus.Text = (ready ? "●  " : "○  ") + DeviceStatus.Text;
        Connect.Content = ready ? T("Disconnect","قطع اتصال") : busy ? T("Cancel","لغو") :
            phone == null ? T("Pair phone","اتصال به گوشی") : T("Connect","اتصال");
        Connect.IsEnabled = busy || (!broken && !scanning && (phone != null || (Devices.SelectedItem != null && Secret.Password.Length >= 43)));
        Scan.IsEnabled = !busy && !scanning && !broken;
        Progress.Visibility = ShowIf(scanning || busy && !ready);
        EmptyDevices.Visibility = ShowIf(Devices.Items.Count == 0);
        Devices.IsEnabled = !busy;
        NewKey.IsEnabled = !busy;
        VoiceChoice.IsEnabled = !busy;
        UpdateAudioLabel();
        Sync.Content = stage != null ? T("Syncing…","در حال همگام‌سازی…") : T("Sync","همگام‌سازی");
        Sync.IsEnabled = ready && stage == null && CanSync;
        var valid = Json.Number(Number.Text).Length > 0;
        var length = Encoding.UTF8.GetByteCount(Body.Text);
        Count.Text = fa ? $"{length} از ۱۰۲۴ بایت" : $"SMS  ·  {length} / 1024 bytes";
        Send.IsEnabled = ready && valid && caps.Flag("send_sms") && !string.IsNullOrWhiteSpace(Body.Text)
            && length <= 1024 && pending.Count == 0;
        Dial.IsEnabled = ready && valid && caps.Flag("dial") && calls.Count == 0 &&
            (Sim.SelectedItem is not Line line || line.Calls &&
             (line.Id != null || !routes.Flag("call_selection_required")));
        var entry = (Thread.SelectedItem as Bubble)?.Sms;
        Read.Content = entry?.Read == true ? T("Mark unread","خوانده‌نشده") : T("Mark read","خوانده‌شده");
        Read.IsEnabled = ready && entry?.Row != null && entry.Direction == "in" && caps.Flag("sms_read_write") && pending.Count == 0;
        Delete.IsEnabled = ready && entry != null && caps.Flag("sms_delete") && pending.Count == 0;
    }

    async void Discover(object sender, RoutedEventArgs e)
    {
        using var cts = new CancellationTokenSource();
        discovering = cts;
        Devices.ItemsSource = null;
        ScanHint.Text = T("Looking for nearby phones…","در حال جست‌وجوی گوشی‌ها…");
        Say(""); Controls();
        try
        {
            var peers = await BluetoothLink.Discover(cts.Token);
            Devices.ItemsSource = peers;
            if (peers.Length == 1) Devices.SelectedIndex = 0;
            ScanHint.Text = T("No Sender found. Keep the pairing screen open and scan again.",
                "فرستنده پیدا نشد. صفحهٔ اتصال را باز نگه دارید و دوباره جست‌وجو کنید.");
        }
        catch { ScanHint.Text = T("Check Bluetooth and adapter availability.","بلوتوث و آداپتور دستگاه را بررسی کنید."); }
        finally { discovering = null; Controls(); }
    }

    void ReadQr(object sender, RoutedEventArgs e)
    {
        var dialog = new OpenFileDialog { Filter = "QR image|*.png;*.jpg;*.jpeg;*.bmp" };
        if (dialog.ShowDialog(this) != true) return;
        try
        {
            using var source = File.OpenRead(dialog.FileName);
            if (source.Length > 20_000_000) throw new FormatException();
            var img = BitmapFrame.Create(source, BitmapCreateOptions.IgnoreColorProfile, BitmapCacheOption.None);
            if ((long)img.PixelWidth * img.PixelHeight > 16000000) throw new FormatException();
            var rgb = new FormatConvertedBitmap(img, PixelFormats.Bgra32, null, 0);
            var buffer = new byte[rgb.PixelWidth * rgb.PixelHeight * 4];
            rgb.CopyPixels(buffer, rgb.PixelWidth * 4, 0);
            var qr = new ZXing.BarcodeReaderGeneric { AutoRotate = true };
            qr.Options.TryHarder = true;
            qr.Options.PossibleFormats = [ZXing.BarcodeFormat.QR_CODE];
            var result = qr.Decode(buffer, rgb.PixelWidth, rgb.PixelHeight, ZXing.RGBLuminanceSource.BitmapFormat.BGRA32);
            var key = Hello.Parse(result?.Text ?? "");
            CryptographicOperations.ZeroMemory(key);
            Secret.Password = result!.Text.Trim();
            Say(T("QR code loaded.","کد با موفقیت خوانده شد."));
        }
        catch { Secret.Clear(); Say(T("Select a clear SBridge QR image.","یک تصویر واضح از کد اتصال انتخاب کنید.")); }
    }

    void KeyChanged(object sender, RoutedEventArgs e) => Controls();
    void DeviceSelected(object sender, SelectionChangedEventArgs e) => Controls();
    async void ConnectClicked(object sender, RoutedEventArgs e)
    {
        if (connecting != null) { Disconnect(); return; }
        if ((Devices.SelectedItem as Peer ?? phone?.Peer) is Peer peer) await Join(peer);
    }

    void Disconnect()
    {
        StopVoice(); voiceRequest = null;
        connecting?.Cancel();
        discovering?.Cancel();
        link?.Cancel();
    }

    async Task Join(Peer peer)
    {
        byte[][] keys;
        try { keys = phone?.Keys ?? [Hello.Parse(Secret.Password)]; }
        catch { Say(T("Invalid pairing key.","کلید اتصال معتبر نیست.")); return; }
        Secret.Clear();
        using var attempts = new CancellationTokenSource();
        connecting = attempts;
        try
        {
            for (var n = 0; n <= 5 && !attempts.IsCancellationRequested; n++)
            {
                if (n > 0)
                {
                    retry = true; Controls();
                    await Task.Delay(TimeSpan.FromSeconds(1 << (n - 1)), attempts.Token);
                }
                using var channel = new BluetoothLink { EnableVoice = VoiceChoice.IsChecked == true };
                link = channel;
                Controls();
                try
                {
                    await channel.Run(peer, keys, rotated =>
                    {
                        attempts.Token.ThrowIfCancellationRequested();
                        phone ??= new Phone { Peer = peer, Keys = rotated };
                        phone.Peer = peer;
                        keys = phone.Keys = rotated;
                        vault.Save(phone);
                        RefreshLabels();
                    }, Receive);
                }
                catch (CryptographicException) { Say(T("Pairing verification failed.","تأیید اتصال انجام نشد.")); break; }
                catch (Exception)
                {
                    if (attempts.IsCancellationRequested) break;
                    if (ready) n = 0;
                    Say(T("Connection lost. Check the Sender and Bluetooth.","اتصال قطع شد. بلوتوث و فرستنده را بررسی کنید."));
                    if (phone == null) break;
                }
                finally
                {
                    StopVoice(); voiceRequest = null; lastSession = 0;
                    ready = false; link = null; stage = null; again = false; battery = "";
                    if (pending.Count > 0) Say(T("No confirmation. Check the phone before trying again.", "تأیید نرسید. ابتدا گوشی را بررسی کنید."));
                    calls.Clear(); caps = new(); pending.Clear(); UpdateRoutes(null); DrawCalls(); Controls();
                }
            }
        }
        catch (OperationCanceledException) { }
        finally
        {
            if (phone == null) foreach (var key in keys) CryptographicOperations.ZeroMemory(key);
            connecting = null; retry = false; Controls();
        }
    }

    void ForgetClicked(object sender, RoutedEventArgs e)
    {
        if (MessageBox.Show(this,T("Remove this pairing and all synced data from this PC?",
            "اتصال و همهٔ اطلاعات همگام‌شده از این رایانه پاک شود؟"),"SBridge",
            MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) == MessageBoxResult.Yes)
        {
            Disconnect();
            try { Clear(); }
            catch { Say(T("Could not clear local data.","پاک‌سازی اطلاعات انجام نشد.")); }
        }
    }

    void Clear()
    {
        StopVoice(); voiceRequest = null; VoiceChoice.IsChecked = false;
        vault.Clear();
        if (phone != null) foreach (var key in phone.Keys) CryptographicOperations.ZeroMemory(key);
        phone = null; broken = false; ready = false; caps = new(); stage = null;
        calls.Clear(); pending.Clear(); Devices.ItemsSource = null;
        Secret.Clear(); Number.Clear(); Search.Clear();
        Body.IsUndoEnabled = false; Body.Clear(); Body.IsUndoEnabled = true;
        Sim.Items.Clear();
        Navigate(0); RefreshLabels(); Say(T("Pairing removed.","اتصال حذف شد."));
    }
}
