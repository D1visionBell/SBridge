using System.Buffers.Binary;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace SBridge;

// The receiver role of docs/protocol-v1.md. The shared fixtures cover both directions.
internal sealed class Hello : IDisposable
{
    readonly ECDiffieHellman local;
    readonly byte[] point;
    public Hello(ECDiffieHellman? key = null)
    {
        local = key ?? ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        var q = local.ExportParameters(false).Q;
        point = [4, .. q.X!, .. q.Y!];
    }

    public static byte[] Parse(string text)
    {
        var value = text.Trim();
        if (value.StartsWith("xcall:v1:", StringComparison.Ordinal)) value = value[9..];
        if (value.Length != 43 || value.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '-' && c != '_'))
            throw new FormatException();
        var padded = value.Replace('-', '+').Replace('_', '/') + "=";
        var secret = Convert.FromBase64String(padded);
        if (Convert.ToBase64String(secret) != padded) throw new FormatException();
        return secret;
    }

    public byte[] Request(byte[][] keys, bool tagged)
    {
        if (keys.Length is < 1 or > 2 || keys.Any(k => k.Length != 32)) throw new InvalidDataException();
        byte[] raw = [1, .. point];
        if (!tagged) return raw;
        var bytes = new List<byte>(raw);
        foreach (var k in keys)
            bytes.AddRange(HMACSHA256.HashData(k, (byte[])[.. "xcall/v1/receiver"u8, .. raw])[..16]);
        return bytes.ToArray();
    }

    public (Wire Wire, byte[] Used, byte[] Next) Accept(byte[] response, byte[][] candidates)
    {
        if (response.Length != 98 || response[0] != 2 || response[1] != 4) throw new InvalidDataException();
        var remote = response[1..66];
        var key = candidates.FirstOrDefault(k => CryptographicOperations.FixedTimeEquals(
            HMACSHA256.HashData(k, (byte[])[.. "xcall/v1/android"u8, .. point, .. remote]), response.AsSpan(66)))
            ?? throw new CryptographicException();
        using var peer = ECDiffieHellman.Create(new ECParameters {
            Curve = ECCurve.NamedCurves.nistP256, Q = new ECPoint { X = remote[1..33], Y = remote[33..] }
        });
        var shared = local.DeriveRawSecretAgreement(peer.PublicKey);
        try
        {
            var salt = HMACSHA256.HashData(key, (byte[])[.. "xcall/v1/kdf"u8, .. point, .. remote]);
            byte[] Derive(string dir) => HKDF.DeriveKey(HashAlgorithmName.SHA256, shared, 32, salt,
                Encoding.ASCII.GetBytes("xcall/v1/" + dir));
            return (new Wire(Derive("c2a"), Derive("a2c")), key, Derive("next"));
        }
        finally { CryptographicOperations.ZeroMemory(shared); }
    }

    public void Dispose() => local.Dispose();
}

internal sealed class Wire(byte[] outbound, byte[] inbound) : IDisposable
{
    private readonly AesGcm encrypt = new(outbound, 16), decrypt = new(inbound, 16);
    ulong tx, rx;

    public byte[] Seal(byte[] payload)
    {
        if (payload.Length > 65536 - 25) throw new InvalidDataException();
        var packet = new byte[25 + payload.Length];
        packet[0] = 3;
        BinaryPrimitives.WriteUInt64BigEndian(packet.AsSpan(1), tx);
        var nonce = new byte[12];
        BinaryPrimitives.WriteUInt64BigEndian(nonce.AsSpan(4), tx);
        encrypt.Encrypt(nonce, payload, packet.AsSpan(9, payload.Length), packet.AsSpan(^16..), packet.AsSpan(0, 9));
        tx = checked(tx + 1);
        return packet;
    }

    public byte[] Open(byte[] packet)
    {
        if (packet.Length is < 25 or > 65536 || packet[0] != 3 ||
            BinaryPrimitives.ReadUInt64BigEndian(packet.AsSpan(1)) != rx) throw new InvalidDataException();
        var output = new byte[packet.Length - 25];
        var nonce = new byte[12];
        BinaryPrimitives.WriteUInt64BigEndian(nonce.AsSpan(4), rx);
        decrypt.Decrypt(nonce, packet.AsSpan(9, output.Length), packet.AsSpan(^16..), output, packet.AsSpan(0, 9));
        rx = checked(rx + 1);
        return output;
    }

    public void Dispose() { encrypt.Dispose(); decrypt.Dispose(); }
}

internal sealed class Frames
{
    readonly byte[] buffer = new byte[65540];
    int count, need = 4;
    public void Feed(ReadOnlySpan<byte> bytes, Action<byte[]> received)
    {
        while (!bytes.IsEmpty)
        {
            var n = Math.Min(bytes.Length, need - count);
            bytes[..n].CopyTo(buffer.AsSpan(count));
            bytes = bytes[n..];
            count += n;
            if (count != need) continue;
            if (need == 4)
            {
                var size = BinaryPrimitives.ReadInt32BigEndian(buffer);
                if (size is < 1 or > 65536) throw new InvalidDataException();
                need = size + 4;
                continue;
            }
            received(buffer[4..count]);
            count = 0;
            need = 4;
        }
    }
}
