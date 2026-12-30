using System.Security.Cryptography;
using System.Runtime.InteropServices;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// Stores raw JSON tokens, never mutable ContentConfig instances, resolved patches or saves.
// All reads validate a content-addressed identity and payload checksum before replay.
internal sealed class CpTokenCache(string directory, long diskBudget = CpTokenCache.DiskBudget, int entryBudget = CpTokenCache.EntryBudget)
{
    internal const long DiskBudget = 256L * 1024 * 1024;
    internal const int EntryBudget = 8192;
    internal const int MaxSourceChars = 2 * 1024 * 1024;
    internal const int MaxEntryBytes = 8 * 1024 * 1024;
    private sealed record Entry(long Bytes, LinkedListNode<string> Node, string? Rejection = null);
    private readonly object gate = new();
    private readonly Dictionary<string, Entry> index = new(StringComparer.Ordinal);
    private readonly LinkedList<string> lru = new();
    private bool indexed;
    private long used, scans, evictions;
    private const string TokenSuffix = ".cpt", RejectionSuffix = ".cpr";

    private void EnsureIndex()
    {
        if (indexed) return;
        Directory.CreateDirectory(directory);
        var files = new DirectoryInfo(directory).EnumerateFiles()
            .Where(f => f.Name.Length == 68 && f.Name[..64].All(Uri.IsHexDigit) &&
                (f.Extension == TokenSuffix || f.Extension == RejectionSuffix))
            .OrderBy(f => f.LastWriteTimeUtc).ThenBy(f => f.Name, StringComparer.Ordinal).ToArray();
        index.Clear(); lru.Clear(); used = 0;
        foreach (var f in files) Track(f.Name, f.Length);
        scans++; indexed = true;
        // Enforce capacity on reopen as well as publication (e.g. budget changed).
        while ((used > diskBudget || index.Count > entryBudget) && lru.First is { } victim)
        {
            try { File.Delete(Path.Combine(directory, victim.Value)); }
            catch (IOException) { break; }
            catch (UnauthorizedAccessException) { break; }
            Forget(victim.Value); evictions++;
        }
    }

    private void Forget(string name)
    {
        if (!index.Remove(name, out var entry)) return;
        used -= entry.Bytes; lru.Remove(entry.Node);
    }
    private void Track(string name, long bytes, string? rejection = null)
    {
        Forget(name);
        index.Add(name, new Entry(bytes, lru.AddLast(name), rejection)); used += bytes;
    }
    private void Touch(string path)
    {
        lock (gate)
        {
            string name = Path.GetFileName(path);
            if (!index.TryGetValue(name, out var entry)) return;
            lru.Remove(entry.Node); lru.AddLast(entry.Node);
        }
    }
    internal (long Scans, long Evictions, int Entries, long Bytes) Snapshot()
    { lock (gate) return (scans, evictions, index.Count, used); }
    internal object Report()
    {
        var s = Snapshot();
        return new { directoryScans = s.Scans, evictions = s.Evictions, entries = s.Entries,
            bytes = s.Bytes, diskBudget, entryBudget };
    }
    private const int Format = 1;
    private const int DepthBudget = 64;
    private const int NodeBudget = 200_000;
    private static readonly UTF8Encoding StrictUtf8 = new(false, true);

    internal static string Key(string identity, string json)
    {
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        hash.AppendData(Encoding.UTF8.GetBytes(identity));
        hash.AppendData([0]);
        hash.AppendData(MemoryMarshal.AsBytes(json.AsSpan()));
        return Convert.ToHexString(hash.GetHashAndReset()).ToLowerInvariant();
    }

    private string PathFor(string key, string suffix = TokenSuffix)
    {
        if (key.Length != 64 || !key.All(Uri.IsHexDigit))
            throw new InvalidDataException("Invalid cache identity.");
        return Path.Combine(directory, key + suffix);
    }

    internal bool TryRead(string key, out JToken? token)
    {
        token = null;
        string path = PathFor(key);
        try
        {
            lock (gate) { EnsureIndex(); if (!index.ContainsKey(Path.GetFileName(path))) return false; }
            var info = new FileInfo(path);
            if (!info.Exists) { lock (gate) Forget(info.Name); return false; }
            if (info.Length < 72 || info.Length > MaxEntryBytes) return false;
            using var stream = File.OpenRead(path);
            if (stream.Length != info.Length || stream.Length > MaxEntryBytes) return false;
            using var reader = new BinaryReader(stream, StrictUtf8, leaveOpen: true);
            if (reader.ReadInt32() != Format || !reader.ReadBytes(32).SequenceEqual(Convert.FromHexString(key))) return false;
            byte[] digest = reader.ReadBytes(32);
            int length = reader.ReadInt32();
            if (length < 1 || length != stream.Length - stream.Position || length > MaxEntryBytes - 72) return false;
            byte[] data = reader.ReadBytes(length);
            if (data.Length != length || !CryptographicOperations.FixedTimeEquals(digest, SHA256.HashData(data))) return false;
            using var body = new MemoryStream(data, writable: false);
            using var bin = new BinaryReader(body, StrictUtf8);
            int nodes = 0;
            JToken result = ReadNode(bin, 0, ref nodes);
            if (body.Position != body.Length || result is not JObject) return false;
            token = result;
            Touch(path);
            return true;
        }
        catch (Exception ex) when (ex is InvalidDataException or IOException or UnauthorizedAccessException or ArgumentException or JsonException or FormatException or OverflowException)
        {
            return false;
        }
    }

    internal static bool TryParse(string json, out JToken? token)
    {
        token = null;
        if (json.Length > MaxSourceChars) return false;
        try
        {
            using var reader = new JsonTextReader(new StringReader(json)) { MaxDepth = DepthBudget };
            JToken result = JToken.Load(reader, new JsonLoadSettings
            {
                DuplicatePropertyNameHandling = DuplicatePropertyNameHandling.Error,
                CommentHandling = CommentHandling.Ignore,
                LineInfoHandling = LineInfoHandling.Ignore
            });
            while (reader.Read())
                if (reader.TokenType != JsonToken.Comment) return false;
            if (result is not JObject) return false;
            token = result;
            return true;
        }
        catch (JsonException) { return false; }
    }

    internal bool TryReadRejection(string key, out string reason)
    {
        reason = "";
        string path = PathFor(key, RejectionSuffix);
        try
        {
            // No directory enumeration and no filesystem read for unknown keys.
            lock (gate)
            {
                EnsureIndex();
                string name = Path.GetFileName(path);
                if (!index.TryGetValue(name, out var entry)) return false;
                if (entry.Rejection is string remembered)
                { reason = remembered; Touch(path); return true; }
                var info = new FileInfo(path);
                if (!info.Exists) { Forget(info.Name); return false; }
                if (info.Length < 66 || info.Length > 128) return false;
                string value = File.ReadAllText(path, StrictUtf8);
                if (!value.StartsWith(key + ":", StringComparison.Ordinal)) return false;
                string candidate = value[65..];
                if (candidate is not ("model-parity" or "token-parse")) return false;
                reason = candidate;
                Track(name, info.Length, candidate);
                return true;
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ArgumentException)
        { return false; }
    }

    internal bool RememberRejection(string key, string reason)
    {
        if (reason is not ("model-parity" or "token-parse")) return false;
        return Publish(PathFor(key, RejectionSuffix), StrictUtf8.GetBytes(key + ":" + reason), reason);
    }

    internal bool TryWrite(string key, JToken token)
    {
        try
        {
            using var envelope = new MemoryStream();
            envelope.Position = 72; // reserve the fixed-size envelope header
            using var writer = new BinaryWriter(envelope, StrictUtf8, leaveOpen: true);
            int nodes = 0;
            WriteNode(writer, token, 0, ref nodes);
            int size = checked((int)envelope.Length);
            if (size > MaxEntryBytes) return false;
            byte[] digest = SHA256.HashData(envelope.GetBuffer().AsSpan(72, size - 72));
            envelope.Position = 0;
            writer.Write(Format);
            writer.Write(Convert.FromHexString(key));
            writer.Write(digest);
            writer.Write(size - 72);
            return Publish(PathFor(key), envelope.GetBuffer().AsSpan(0, size));
        }
        catch (Exception ex) when (ex is InvalidDataException or IOException or UnauthorizedAccessException or ArgumentException or JsonException or OverflowException)
        { return false; }
    }

    private bool Publish(string path, ReadOnlySpan<byte> bytes, string? rejection = null)
    {
        lock (gate)
        {
            string name = Path.GetFileName(path);
            string temp = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
            try
            {
                EnsureIndex();
                if (!MakeRoom(name, bytes.Length)) return false;
                using (var file = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                    file.Write(bytes);
                File.Move(temp, path, overwrite: true);
                Track(name, bytes.Length, rejection);
                return true;
            }
            catch (DirectoryNotFoundException) { indexed = false; return false; }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ArgumentException)
            { return false; }
            finally { try { File.Delete(temp); } catch (IOException) { } catch (UnauthorizedAccessException) { } }
        }
    }

    private bool MakeRoom(string replaced, long bytes)
    {
        if (bytes > diskBudget || entryBudget < 1) return false;
        bool Fits() => used - (index.TryGetValue(replaced, out var old) ? old.Bytes : 0) + bytes <= diskBudget
            && index.Count - (index.ContainsKey(replaced) ? 1 : 0) < entryBudget;
        while (!Fits())
        {
            var victim = lru.First;
            if (victim?.Value == replaced) victim = victim.Next;
            if (victim == null) return false;
            File.Delete(Path.Combine(directory, victim.Value));
            Forget(victim.Value);
            evictions++;
        }
        return true;
    }

    private static void Check(int depth, ref int nodes)
    {
        if (depth > DepthBudget || ++nodes > NodeBudget) throw new InvalidDataException("Cache tree budget exceeded.");
    }

    private static void WriteNode(BinaryWriter w, JToken token, int depth, ref int nodes)
    {
        Check(depth, ref nodes);
        w.Write((byte)token.Type);
        switch (token)
        {
            case JObject obj:
                w.Write(obj.Count);
                foreach (var p in obj.Properties()) { w.Write(p.Name); WriteNode(w, p.Value, depth + 1, ref nodes); }
                break;
            case JArray array:
                w.Write(array.Count);
                foreach (var item in array) WriteNode(w, item, depth + 1, ref nodes);
                break;
            case JValue { Type: JTokenType.String } value: w.Write((string)value.Value!); break;
            case JValue { Type: JTokenType.Integer, Value: long number }: w.Write(number); break;
            case JValue { Type: JTokenType.Float, Value: double number } when double.IsFinite(number): w.Write(number); break;
            case JValue { Type: JTokenType.Boolean } value: w.Write((bool)value.Value!); break;
            case JValue { Type: JTokenType.Null }: break;
            default: throw new InvalidDataException("Unsupported JSON token; use original parser.");
        }
        if (w.BaseStream.Length > MaxEntryBytes) throw new InvalidDataException("Cache size budget exceeded.");
    }

    private static JToken ReadNode(BinaryReader r, int depth, ref int nodes)
    {
        Check(depth, ref nodes);
        switch ((JTokenType)r.ReadByte())
        {
            case JTokenType.Object:
                var obj = new JObject();
                int count = ReadCount(r);
                for (int i = 0; i < count; i++) obj.Add(ReadString(r), ReadNode(r, depth + 1, ref nodes));
                return obj;
            case JTokenType.Array:
                var array = new JArray();
                int size = ReadCount(r);
                for (int i = 0; i < size; i++) array.Add(ReadNode(r, depth + 1, ref nodes));
                return array;
            case JTokenType.String: return new JValue(ReadString(r));
            case JTokenType.Integer: return new JValue(r.ReadInt64());
            case JTokenType.Float:
                double n = r.ReadDouble();
                if (!double.IsFinite(n)) throw new InvalidDataException("Nonfinite number.");
                return new JValue(n);
            case JTokenType.Boolean: return new JValue(r.ReadBoolean());
            case JTokenType.Null: return JValue.CreateNull();
            default: throw new InvalidDataException("Unsupported cached JSON token.");
        }
    }

    private static string ReadString(BinaryReader reader)
    {
        int length = reader.Read7BitEncodedInt();
        if (length < 0 || length > reader.BaseStream.Length - reader.BaseStream.Position || length > MaxEntryBytes)
            throw new InvalidDataException("Invalid cached string length.");
        byte[] bytes = reader.ReadBytes(length);
        if (bytes.Length != length) throw new EndOfStreamException();
        return StrictUtf8.GetString(bytes);
    }

    private static int ReadCount(BinaryReader reader)
    {
        int count = reader.ReadInt32();
        if (count < 0 || count > NodeBudget) throw new InvalidDataException("Invalid child count.");
        return count;
    }
}
