using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.IO;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading.Channels;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Bluetooth.GenericAttributeProfile;

namespace SBridge;

internal sealed record Peer(ulong Address, string Name)
{
    public override string ToString() => $"{Name}   ·   {Address & 0xFFFF:X4}";
}

internal sealed class BluetoothLink : IDisposable
{
    // SBridge BLE family: service ...cafe8, +1 receive, +2 transmit, +3 audioIn,
    // +4 audioOut, +5 receiverKeys (matches Android Wire.kt / iOS). The xcall:v1:
    // pairing prefix and xcall/v1/* HMAC/HKDF labels in Wire.cs stay unchanged.
    static Guid Id(int suffix) => Guid.Parse($"0e51b904-04b6-410f-a049-60cff85cafe{8 + suffix:x}");
    readonly Channel<byte[]> fragments = Channel.CreateBounded<byte[]>(1024);
    readonly SemaphoreSlim writer = new(1, 1);
    readonly CancellationTokenSource stop = new();
    readonly CancellationToken token;
    BluetoothLEDevice? device;
    GattDeviceService? service;
    GattCharacteristic? rx, tx, audioIn, audioOut;
    public int AudioLimit { get; private set; }
    public bool CanStream => AudioLimit >= 20;
    public volatile VoiceSession? Voice;
    public bool EnableVoice { get; init; }

    void AudioChanged(GattCharacteristic _, GattValueChangedEventArgs e)
    {
        try { Voice?.Receive(e.CharacteristicValue.ToArray()); }
        catch (Exception) { if (!closed) Cancel(); }
    }

    async Task SubscribeVoice(IReadOnlyList<GattCharacteristic> list)
    {
        if (!EnableVoice) return;
        audioIn = list.FirstOrDefault(c => c.Uuid == Id(3) &&
            c.CharacteristicProperties.HasFlag(GattCharacteristicProperties.WriteWithoutResponse));
        audioOut = list.FirstOrDefault(c => c.Uuid == Id(4) &&
            c.CharacteristicProperties.HasFlag(GattCharacteristicProperties.Notify));
        int limit = Math.Min(512, service!.Session.MaxPduSize - 3) - AudioPackets.Overhead;
        if (audioIn == null || audioOut == null || limit < 20) return;
        try
        {
            audioOut.ValueChanged += AudioChanged;
            if (await audioOut.WriteClientCharacteristicConfigurationDescriptorAsync(
                GattClientCharacteristicConfigurationDescriptorValue.Notify).AsTask(token) == GattCommunicationStatus.Success)
                AudioLimit = limit;
        }
        catch (Exception) when (!token.IsCancellationRequested) { AudioLimit = 0; }
    }

    public async Task WriteAudio(byte[] packet, CancellationToken call)
    {
        if (!CanStream || packet.Length > AudioLimit + AudioPackets.Overhead) throw new InvalidDataException();
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(call, token);
        limit.CancelAfter(TimeSpan.FromMilliseconds(800));
        var result = await audioIn!.WriteValueAsync(packet.AsBuffer(), GattWriteOption.WriteWithoutResponse)
            .AsTask(limit.Token).ConfigureAwait(false);
        if (result != GattCommunicationStatus.Success) throw new IOException();
    }
    Wire? wire;
    bool closed;

    public BluetoothLink() => token = stop.Token;

    public static async Task<Peer[]> Discover(CancellationToken ct)
    {
        var adapter = await BluetoothAdapter.GetDefaultAsync().AsTask(ct);
        if (adapter?.IsCentralRoleSupported != true) throw new NotSupportedException();
        var seen = new ConcurrentDictionary<ulong, Peer>();
        var names = new ConcurrentDictionary<ulong, string>();
        var watcher = new BluetoothLEAdvertisementWatcher { ScanningMode = BluetoothLEScanningMode.Active };
        watcher.Received += (_, e) =>
        {
            var name = e.Advertisement.LocalName;
            if (!string.IsNullOrWhiteSpace(name))
                names[e.BluetoothAddress] = new string(name.Where(c => !char.IsControl(c)).Take(64).ToArray());
            if (e.Advertisement.ServiceUuids.Contains(Id(0)))
                seen[e.BluetoothAddress] = new(e.BluetoothAddress, "SBridge");
        };
        watcher.Start();
        try
        {
            await Task.Delay(5500, ct);
            if (watcher.Status == BluetoothLEAdvertisementWatcherStatus.Aborted) throw new NotSupportedException();
        }
        finally { watcher.Stop(); }
        return seen.Values.Select(p => p with { Name = names.GetValueOrDefault(p.Address, p.Name) }).ToArray();
    }

    void Changed(GattCharacteristic _, GattValueChangedEventArgs e)
    {
        try { if (!fragments.Writer.TryWrite(e.CharacteristicValue.ToArray())) Cancel(); }
        catch { Cancel(); }
    }

    void StateChanged(BluetoothLEDevice sender, object _)
    {
        if (sender.ConnectionStatus == BluetoothConnectionStatus.Disconnected) Cancel();
    }

    public async Task Run(Peer peer, byte[][] keys, Action<byte[][]> persist, Func<JsonObject, Task> receive)
    {
        stop.CancelAfter(TimeSpan.FromSeconds(35));
        device = await BluetoothLEDevice.FromBluetoothAddressAsync(peer.Address).AsTask(token)
            ?? throw new IOException();
        var svc = await device.GetGattServicesForUuidAsync(Id(0), BluetoothCacheMode.Uncached).AsTask(token);
        if (svc.Status != GattCommunicationStatus.Success || svc.Services.Count == 0) throw new IOException();
        service = svc.Services[0];
        var chars = await service.GetCharacteristicsAsync(BluetoothCacheMode.Uncached).AsTask(token);
        if (chars.Status != GattCommunicationStatus.Success) throw new IOException();
        rx = chars.Characteristics.Single(c => c.Uuid == Id(1));
        tx = chars.Characteristics.Single(c => c.Uuid == Id(2));
        device.ConnectionStatusChanged += StateChanged;
        await SubscribeVoice(chars.Characteristics);
        tx.ValueChanged += Changed;
        if (await tx.WriteClientCharacteristicConfigurationDescriptorAsync(
            GattClientCharacteristicConfigurationDescriptorValue.Indicate).AsTask(token) != GattCommunicationStatus.Success)
            throw new IOException();

        using var hello = new Hello();
        await Write(hello.Request(keys, chars.Characteristics.Any(c => c.Uuid == Id(5))));
        var reader = new Frames();
        var complete = new Queue<byte[]>();
        bool ready = false;
        while (true)
        {
            var part = await fragments.Reader.ReadAsync(token);
            reader.Feed(part, complete.Enqueue);
            while (complete.TryDequeue(out var frame))
            {
                token.ThrowIfCancellationRequested();
                if (wire == null)
                {
                    var proof = hello.Accept(frame, keys);
                    wire = proof.Wire;
                    // Store both candidates before acknowledging rotation, including on lost ready.
                    persist([proof.Used, proof.Next]);
                    await Send(new { type = "ready", rekey = "1", unpair = "1", ping_reply = "1",
                        sms_tombstones = "1", call_progress = "1", call_controls = "1",
                        call_ownership = "1", audio_route_v2 = CanStream ? "1" : "0",
                        audio_pairs = CanStream ? "1" : "0", device_name = "SBridge Windows" });
                    continue;
                }
                var item = JsonNode.Parse(wire.Open(frame))?.AsObject() ?? throw new InvalidDataException();
                if (!ready)
                {
                    if (item.Text("type") != "ready") throw new InvalidDataException();
                    ready = true;
                    stop.CancelAfter(Timeout.InfiniteTimeSpan);
                }
                await receive(item);
            }
        }
    }

    public async Task Send(object message)
    {
        await writer.WaitAsync(token);
        try
        {
            token.ThrowIfCancellationRequested();
            await Write((wire ?? throw new IOException()).Seal(JsonSerializer.SerializeToUtf8Bytes(message)));
        }
        catch { Cancel(); throw; }
        finally { writer.Release(); }
    }

    async Task Write(byte[] data)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(20));
        var packet = new byte[4 + data.Length];
        BinaryPrimitives.WriteInt32BigEndian(packet, data.Length);
        data.CopyTo(packet, 4);
        var size = Math.Clamp(service!.Session.MaxPduSize - 3, 20, 180);
        for (int i = 0; i < packet.Length; i += size)
        {
            var chunk = packet.AsBuffer(i, Math.Min(size, packet.Length - i));
            var status = await rx!.WriteValueAsync(chunk, GattWriteOption.WriteWithResponse).AsTask(deadline.Token);
            if (status != GattCommunicationStatus.Success) throw new IOException();
        }
    }

    public void Cancel() { if (!closed) stop.Cancel(); }
    public void Dispose()
    {
        if (closed) return;
        Cancel();
        closed = true;
        if (audioOut != null) audioOut.ValueChanged -= AudioChanged;
        if (tx != null) tx.ValueChanged -= Changed;
        if (device != null) device.ConnectionStatusChanged -= StateChanged;
        service?.Dispose();
        device?.Dispose();
        wire?.Dispose();
    }
}
