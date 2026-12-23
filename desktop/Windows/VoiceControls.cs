using System.Security.Cryptography;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;

namespace SBridge;

public partial class MainWindow
{
    VoiceSession? voice;
    string? voiceRequest;
    JsonObject? pendingOffer;
    int lastSession;
    bool voiceReady, voiceMuted;

    void VoiceChoiceChanged(object sender, RoutedEventArgs e)
    {
        if (IsInitialized) UpdateAudioLabel();
    }

    void UpdateAudioLabel()
    {
        AudioInfo.Text = voice is { Active: true } ?
            (voice.Uplink && !voice.Muted ? T("PC audio · Microphone on", "صدای رایانه · میکروفون روشن") :
                T("PC audio · Listening only","صدای رایانه · فقط شنیدن")) :
            voice != null ? T("Preparing PC audio…","در حال آماده‌سازی صدا…") :
            VoiceChoice.IsChecked != true ? T("Audio stays on the phone.","صدا روی گوشی می‌ماند.") :
            ready && (link?.CanStream != true || caps.Text("audio") == "none") ?
                T("PC audio unavailable. Check Bluetooth and Sender audio settings.",
                    "صدای رایانه در دسترس نیست. بلوتوث و تنظیمات صدای فرستنده را بررسی کنید.") :
                T("PC audio requested. Use headphones to avoid echo.","صدای رایانه انتخاب شده است. برای جلوگیری از اکو از هدفون استفاده کنید.");
    }

    void RequestVoice(string id)
    {
        if (!ready || link?.CanStream != true || VoiceChoice.IsChecked != true) return;
        StopVoice();
        voiceRequest = id;
        voiceMuted = false;
    }

    internal static bool AllowsAudio(string mode, bool microphone) =>
        mode == "two_way" || (mode == "listen" && !microphone);

    bool CanUseVoice(string id) => ready && VoiceChoice.IsChecked == true && link?.CanStream == true &&
        voiceRequest == id && caps.Flag("control") && caps.Flag("audio_route_v2") &&
        calls.TryGetValue(id, out var call) && call.Text("state") == "active" &&
        call.Text("owner") is ("" or "receiver") && call["call_control"]?.GetValue<bool>() != false;

    void StopVoice()
    {
        voiceReady = false;
        pendingOffer = null;
        if (link != null) link.Voice = null;
        var old = voice;
        voice = null;
        old?.Dispose();
    }

    void OfferVoice(string id, JsonObject offer)
    {
        if (voiceRequest != id || link?.CanStream != true || offer.Flag("audio_calibration") ||
            offer.Text("audio_media") is not ("" or "gatt") || offer.Flag("lan_pcm_10")) return;
        int session = offer["audio_session"]?.GetValue<int>() ?? 0;
        if (session <= lastSession) return;
        if (!CanUseVoice(id)) { pendingOffer = offer; return; }
        StopVoice();
        lastSession = session;
        byte[] key = Convert.FromBase64String(offer.Text("key"));
        try
        {
            if (key.Length != 32 || !AllowsAudio(caps.Text("audio"), offer.Flag("uplink"))) return;
            var stream = new VoiceSession(id, session, key, offer.Flag("uplink"), offer.Flag("audio_pairs"),
                link, failed => Dispatcher.InvokeAsync(() => VoiceFailed(failed)));
            voice = link.Voice = stream;
            if (voiceMuted) stream.ToggleMute();
            _ = StartVoice(stream);
        }
        catch (Exception) { StopVoice(); Say(T("Cannot initialize PC audio.","راه‌اندازی صدای رایانه ممکن نشد.")); }
        finally { CryptographicOperations.ZeroMemory(key); }
    }

    async Task StartVoice(VoiceSession stream)
    {
        try
        {
            DrawCalls();
            await stream.Prepare();
            if (voice != stream || !CanUseVoice(stream.Id)) return;
            voiceReady = true;
            for (int attempt = 0; attempt < 2; attempt++)
            {
                await Transmit(new { type = "audio_ready", id = stream.Id, audio_session = stream.Session, ready_id = 1 });
                await Task.Delay(3000);
                if (voice != stream || stream.Active || !CanUseVoice(stream.Id)) return;
            }
            VoiceFailed(stream);
        }
        catch (Exception) { VoiceFailed(stream); }
    }

    void VoiceFailed(VoiceSession stream)
    {
        if (voice != stream) return;
        ReleaseVoice(stream);
        Say(T("PC audio stopped. Check audio devices and microphone access.",
            "صدای رایانه متوقف شد. دستگاه صوتی و مجوز میکروفون را بررسی کنید."));
    }

    void ReleaseVoice(VoiceSession stream)
    {
        if (voice != stream) return;
        StopVoice();
        voiceRequest = null;
        DrawCalls();
        _ = Transmit(new { type = "audio_paused", id = stream.Id, audio_session = stream.Session, ready_id = 1 });
    }

    void DrawVoice(WrapPanel bar, VoiceSession stream)
    {
        var label = !stream.Active ? T("Connecting audio…","اتصال صدا…") :
            stream.Uplink && !stream.Muted ? T("Mic on","میکروفون روشن") : T("Listen only","فقط شنیدن");
        bar.Children.Add(new TextBlock { Text = label, VerticalAlignment = VerticalAlignment.Center, Margin = new(0,0,10,0) });
        if (stream.Uplink)
        {
            var mute = new Button { Content = stream.Muted ? T("Unmute","وصل میکروفون") : T("Mute","قطع میکروفون") };
            mute.Click += (_, _) =>
            {
                if (voice != stream) return;
                stream.ToggleMute(); voiceMuted = stream.Muted; DrawCalls();
            };
            bar.Children.Add(mute);
        }
        var stop = new Button { Content = T("Stop PC audio","توقف صدای رایانه") };
        stop.Click += (_, _) => ReleaseVoice(stream);
        bar.Children.Add(stop);
    }
}
