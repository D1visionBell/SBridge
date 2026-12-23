using System.Buffers.Binary;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Threading.Channels;
using Concentus;
using Concentus.Enums;
using NAudio.Wave;

namespace SBridge;

// Audio packets have independent sequence numbers and may be dropped by BLE.
internal sealed class AudioPackets(byte[] key) : IDisposable
{
    readonly AesGcm toPhone = new(key, 16), fromPhone = new(key, 16);
    long transmit, received = -1;
    public const int Overhead = 21;

    public byte[] Seal(ReadOnlySpan<byte> payload)
    {
        if (payload.Length is < 1 or > 1024) throw new InvalidDataException();
        var packet = new byte[Overhead + payload.Length];
        packet[0] = 5;
        BinaryPrimitives.WriteUInt32BigEndian(packet.AsSpan(1), checked((uint)transmit++));
        Span<byte> nonce = stackalloc byte[12];
        nonce.Clear();
        nonce[3] = 2;
        packet.AsSpan(1, 4).CopyTo(nonce[8..]);
        toPhone.Encrypt(nonce, payload, packet.AsSpan(5, payload.Length), packet.AsSpan(^16..), packet.AsSpan(0,5));
        return packet;
    }

    public byte[]? Open(ReadOnlySpan<byte> packet, out int missing)
    {
        missing = 0;
        if (packet.Length is <= Overhead or > 1045 || packet[0] != 5) return null;
        var sequence = BinaryPrimitives.ReadUInt32BigEndian(packet[1..]);
        if (sequence <= received) return null;
        Span<byte> nonce = stackalloc byte[12];
        nonce.Clear();
        nonce[3] = 1;
        packet.Slice(1,4).CopyTo(nonce[8..]);
        var payload = new byte[packet.Length - Overhead];
        try { fromPhone.Decrypt(nonce, packet[5..^16], packet[^16..], payload, packet[..5]); }
        catch (CryptographicException) { return null; }
        missing = received < 0 ? 0 : (int)Math.Min(2, sequence - received - 1);
        received = sequence;
        return payload;
    }

    public void Dispose() { toPhone.Dispose(); fromPhone.Dispose(); }
}

internal sealed class VoiceCodec : IDisposable
{
    public const int Samples = 960;
    readonly IOpusDecoder decoder = OpusCodecFactory.CreateDecoder(48000, 1);
    readonly IOpusEncoder encoder = OpusCodecFactory.CreateEncoder(48000, 1, OpusApplication.OPUS_APPLICATION_VOIP);
    readonly int limit;

    public VoiceCodec(int frameBytes)
    {
        limit = Math.Clamp(frameBytes, 20, 96);
        encoder.Bitrate = Math.Min(24000, limit * 350);
        encoder.Complexity = 6;
    }

    public byte[] Encode(ReadOnlySpan<byte> pcm)
    {
        if (pcm.Length != Samples * 2) throw new InvalidDataException();
        Span<byte> encoded = stackalloc byte[limit];
        int n = encoder.Encode(MemoryMarshal.Cast<byte, short>(pcm), Samples, encoded, limit);
        return encoded[..n].ToArray();
    }

    public byte[] Decode(ReadOnlySpan<byte> payload)
    {
        byte[] pcm = new byte[Samples * 2];
        if (decoder.Decode(payload, MemoryMarshal.Cast<byte,short>(pcm), Samples, false) != Samples)
            throw new InvalidDataException();
        return pcm;
    }

    public void Dispose() { encoder.Dispose(); decoder.Dispose(); }
}

// One object owns a single audio_session. Media never shares the reliable control framing queue.
internal sealed class VoiceSession : IDisposable
{
    readonly AudioPackets packets;
    readonly VoiceCodec codec;
    readonly WaveOutEvent output = new() { DesiredLatency = 60, NumberOfBuffers = 3 };
    readonly BufferedWaveProvider playback = new(new WaveFormat(48000, 16, 1))
        { BufferDuration = TimeSpan.FromMilliseconds(180), DiscardOnBufferOverflow = true };
    readonly WaveInEvent? input;
    readonly TaskCompletionSource microphone = new(TaskCreationOptions.RunContinuationsAsynchronously);
    readonly Channel<byte[]> queue = Channel.CreateBounded<byte[]>(new BoundedChannelOptions(3)
        { SingleReader = false, FullMode = BoundedChannelFullMode.DropOldest });
    readonly CancellationTokenSource stop = new();
    readonly object gate = new();
    readonly BluetoothLink link;
    readonly Action<VoiceSession> failure;
    readonly bool paired;
    volatile bool active, muted, closed;
    byte[] frame = new byte[VoiceCodec.Samples * 2];
    int filled;
    public string Id { get; }
    public int Session { get; }
    public bool Active => active;
    public bool Uplink => input != null;
    public bool Muted => muted;

    public VoiceSession(string id, int session, byte[] key, bool uplink, bool pairs, BluetoothLink channel,
        Action<VoiceSession> failed)
    {
        Id = id; Session = session; paired = pairs; link = channel; failure = failed;
        packets = new(key);
        codec = new(channel.AudioLimit);
        if (uplink) input = new WaveInEvent { WaveFormat = playback.WaveFormat, BufferMilliseconds = 20, NumberOfBuffers = 3 };
    }

    public async Task Prepare()
    {
        output.PlaybackStopped += (_, _) => { if (!closed) failure(this); };
        output.Init(playback);
        output.Play();
        if (input == null) return;
        input.DataAvailable += Capture;
        input.RecordingStopped += (_, _) => { if (!closed) failure(this); };
        input.StartRecording();
        await microphone.Task.WaitAsync(TimeSpan.FromSeconds(3), stop.Token);
        if (!closed) _ = Pump(stop.Token);
    }

    public void Activate() { if (!closed) active = true; }

    public void ToggleMute()
    {
        lock (gate)
        {
            muted = !muted;
            filled = 0;
            Array.Clear(frame);
            while (queue.Reader.TryRead(out _)) { }
        }
    }

    void Capture(object? sender, WaveInEventArgs e)
    {
        if (closed || e.BytesRecorded <= 0) return;
        microphone.TrySetResult();
        lock (gate)
        {
            if (!active || muted || closed) return;
            var data = e.Buffer.AsSpan(0, e.BytesRecorded);
            while (!data.IsEmpty)
            {
                var count = Math.Min(frame.Length - filled, data.Length);
                data[..count].CopyTo(frame.AsSpan(filled));
                filled += count;
                data = data[count..];
                if (filled < frame.Length) continue;
                queue.Writer.TryWrite(frame);
                frame = new byte[VoiceCodec.Samples * 2];
                filled = 0;
            }
        }
    }

    async Task Pump(CancellationToken token)
    {
        try
        {
            await foreach (var pcm in queue.Reader.ReadAllAsync(token).ConfigureAwait(false))
            {
                byte[] packet;
                lock (gate)
                {
                    if (!active || muted || closed) continue;
                    packet = packets.Seal(codec.Encode(pcm));
                }
                if (!muted && active) await link.WriteAudio(packet, token).ConfigureAwait(false);
            }
        }
        catch (Exception) { if (!closed) failure(this); }
    }

    public void Receive(byte[] packet)
    {
        lock (gate)
        {
            if (closed || !active) return;
            var data = packets.Open(packet, out int lost);
            if (data == null) return;
            int split = 0;
            if (paired)
            {
                if (data.Length < 4) return;
                split = 2 + BinaryPrimitives.ReadUInt16BigEndian(data);
                if (split <= 2 || split >= data.Length) return;
            }
            try
            {
                if (playback.BufferedDuration.TotalMilliseconds > 120) playback.ClearBuffer();
                for (int i = 0; i < Math.Min(2, lost * (paired ? 2 : 1)); i++) Play([]);
                if (paired) Play(data.AsSpan(2, split - 2));
                Play(data.AsSpan(split));
            }
            catch (Exception) { failure(this); }
        }
    }

    void Play(ReadOnlySpan<byte> frame)
    {
        var pcm = codec.Decode(frame);
        playback.AddSamples(pcm, 0, pcm.Length);
    }

    public void Dispose()
    {
        if (closed) return;
        closed = true; active = false;
        stop.Cancel();
        queue.Writer.TryComplete();
        // An unplugged device must not interrupt cleanup of the other endpoint or the session key.
        if (input != null)
        {
            input.DataAvailable -= Capture;
            try { input.Dispose(); } catch (NAudio.MmException) { }
        }
        try { output.Dispose(); } catch (NAudio.MmException) { }
        lock (gate) { Array.Clear(frame); packets.Dispose(); codec.Dispose(); }
        stop.Dispose();
    }
}
