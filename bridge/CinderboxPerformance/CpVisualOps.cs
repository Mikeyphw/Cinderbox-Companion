using System.Globalization;
using System.Numerics;
using System.Runtime.InteropServices;

namespace CinderboxPerformance;

internal static class CpVisualOps
{
    internal const int MinOpaquePixels = 256;
    internal static bool TryRegion(int length, int sourceWidth, int sourceHeight, int x, int y, int width, int height,
        int startRow, out int offset, out int count)
    {
        offset = count = 0;
        if (x < 0 || y < 0 || width <= 0 || height <= 0 || startRow < 0 ||
            (long)x + width > sourceWidth || (long)y + height > sourceHeight) return false;
        long first = (long)startRow * width, total = (long)width * height;
        if (total < MinOpaquePixels || first + total > length) return false;
        offset = (int)first; count = (int)total;
        return true;
    }

    internal static bool AllOpaque(ReadOnlySpan<uint> data, int offset, int count)
    {
        if (offset < 0 || count <= 0 || offset > data.Length || count > data.Length - offset) return false;
        data = data.Slice(offset, count);
        const uint mask = 0xff000000;
        int i = 0;
        if (Vector.IsHardwareAccelerated)
        {
            var alpha = new Vector<uint>(mask);
            for (; i <= data.Length - Vector<uint>.Count; i += Vector<uint>.Count)
                if (!Vector.EqualsAll(new Vector<uint>(data.Slice(i, Vector<uint>.Count)) & alpha, alpha)) return false;
        }
        for (; i < data.Length; i++) if ((data[i] & mask) != mask) return false;
        return true;
    }

    internal static bool ScanColors<T>(Array data, int offset, int count) where T : struct =>
        data is T[] colors && AllOpaque(MemoryMarshal.Cast<T, uint>(colors.AsSpan()), offset, count);

    // Only accept provably valid strings; original CP supplies every invalid-input error.
    internal static bool ValidWarp(string? warp)
    {
        if (warp == null) return false;
        ReadOnlySpan<char> remaining = warp.AsSpan();
        for (int field = 0; field < 5; field++)
        {
            int sep = remaining.IndexOf(' ');
            if ((field == 4) != (sep < 0)) return false;
            ReadOnlySpan<char> token = sep < 0 ? remaining : remaining[..sep];
            if (field == 2)
            {
                if (token.Trim().IsEmpty) return false;
            }
            else
            {
                if (!int.TryParse(token, NumberStyles.Integer, CultureInfo.CurrentCulture, out _)) return false;
                foreach (char ch in token) if (!char.IsDigit(ch) && ch != '-') return false;
            }
            if (sep >= 0) remaining = remaining[(sep + 1)..];
        }
        return true;
    }
}

// Only original normalizer outputs are admitted; no map/tilesheet references retained.
internal sealed class CpTilesheetCache
{
    internal const int MaxEntries = 512, MaxChars = 1024;
    private readonly Dictionary<string, string> values = new(StringComparer.Ordinal);
    internal bool TryGet(string key, out string result)
    {
        lock (values) return values.TryGetValue(key, out result!);
    }
    internal void Add(string key, string value)
    {
        if (key.Length > MaxChars || value.Length > MaxChars) return;
        lock (values)
        {
            if (values.Count >= MaxEntries && !values.ContainsKey(key)) values.Clear();
            values[key] = value;
        }
    }
    internal int Count { get { lock (values) return values.Count; } }
    internal void Clear() { lock (values) values.Clear(); }
}
