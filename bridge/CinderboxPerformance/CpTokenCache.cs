using System.Security.Cryptography;
using System.Runtime.InteropServices;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// Stores raw JSON tokens, never mutable ContentConfig instances, resolved patches or saves.
// All reads validate a content-addressed identity and payload checksum before replay.
internal sealed class CpTokenCache(string directory)
{
    internal const int MaxSourceChars = 2 * 1024 * 1024;
    internal const int MaxEntryBytes = 8 * 1024 * 1024;
    private const long DiskBudget = 64L * 1024 * 1024;
    private const int EntryBudget = 256;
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

    private string PathFor(string key)
    {
        if (key.Length != 64 || !key.All(Uri.IsHexDigit))
            throw new InvalidDataException("Invalid cache identity.");
        return Path.Combine(directory, key + ".cpt");
    }

    internal bool TryRead(string key, out JToken? token)
    {
        token = null;
        string path = PathFor(key);
        try
        {
            var info = new FileInfo(path);
            if (!info.Exists || info.Length < 72 || info.Length > MaxEntryBytes) return false;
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

    internal bool TryWrite(string key, JToken token)
    {
        string path = PathFor(key);
        string temp = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            using var body = new MemoryStream();
            using (var writer = new BinaryWriter(body, StrictUtf8, leaveOpen: true))
            {
                int nodes = 0;
                WriteNode(writer, token, 0, ref nodes);
            }
            if (body.Length > MaxEntryBytes - 72) return false;
            byte[] data = body.ToArray();
            Directory.CreateDirectory(directory);
            // Cache is optional. Refuse a write if pruning can't make room.
            if (!MakeRoom(path, data.Length + 72)) return false;
            using (var file = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            using (var writer = new BinaryWriter(file, StrictUtf8))
            {
                writer.Write(Format);
                writer.Write(Convert.FromHexString(key));
                writer.Write(SHA256.HashData(data));
                writer.Write(data.Length);
                writer.Write(data);
            }
            File.Move(temp, path, overwrite: true);
            return true;
        }
        catch (Exception ex) when (ex is InvalidDataException or IOException or UnauthorizedAccessException or ArgumentException or JsonException or OverflowException)
        { return false; }
        finally { try { File.Delete(temp); } catch (IOException) { } catch (UnauthorizedAccessException) { } }
    }

    private bool MakeRoom(string replaced, long bytes)
    {
        var files = new DirectoryInfo(directory).EnumerateFiles("*.cpt")
            .Where(f => f.Name.Length == 68 && f.Name[..64].All(Uri.IsHexDigit) && f.FullName != replaced)
            .OrderBy(f => f.LastWriteTimeUtc).ToList();
        long used = files.Sum(f => f.Length);
        int count = files.Count;
        foreach (var file in files)
        {
            if (used + bytes <= DiskBudget && count < EntryBudget) break;
            long length = file.Length;
            file.Delete();
            used -= length;
            count--;
        }
        return used + bytes <= DiskBudget && count < EntryBudget;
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
