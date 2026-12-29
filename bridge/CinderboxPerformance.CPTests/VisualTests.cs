using CinderboxPerformance;
using System.Globalization;

internal static class VisualTests
{
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    internal static void Run()
    {
        uint[] pixels = Enumerable.Repeat(0xff123456u, 2048).ToArray();
        pixels[0] = 0; pixels[1024] = 0xfeffffff;
        Check(CpVisualOps.TryRegion(pixels.Length, 32, 64, 0, 8, 32, 8, 8, out int offset, out int count)
            && offset == 256 && count == 256, "exact contiguous slice including row offset");
        Check(CpVisualOps.AllOpaque(pixels, offset, count), "ignore outside source slice");
        Check(!CpVisualOps.AllOpaque(pixels, 0, 256), "transparent source falls back");
        Check(!CpVisualOps.AllOpaque(pixels, 1000, 100), "partial alpha falls back");
        Check(!CpVisualOps.AllOpaque(pixels, -1, 256) && !CpVisualOps.AllOpaque(pixels, 2047, 2) &&
            !CpVisualOps.AllOpaque(pixels, 0, 0), "invalid slices");
        Check(!CpVisualOps.TryRegion(20, 32, 64, 0, 0, 32, 8, 0, out _, out _), "short raw buffer");
        Check(!CpVisualOps.TryRegion(int.MaxValue, int.MaxValue, int.MaxValue, 1, 0, int.MaxValue, 2, 0, out _, out _), "overflow bounds");
        Check(!CpVisualOps.TryRegion(2048, 32, 64, 0, 0, 32, 0, 0, out _, out _), "empty region");
        Check(!CpVisualOps.TryRegion(2048, 32, 64, 0, 0, 32, 2, 0, out _, out _), "small region bypass");
        Check(CpVisualOps.ScanColors<uint>(pixels, 256, 257), "typed packed scanner");
        pixels[512] = 0x05ffffff;
        Check(!CpVisualOps.ScanColors<uint>(pixels, 256, 257), "vector tail checks last pixel");
        bool Original(string? warp)
        {
            if (warp == null) return false;
            string[] parts = warp.Split(' ');
            return parts.Length == 5 && new[] {parts[0],parts[1],parts[3],parts[4]}
                .All(part => int.TryParse(part, out _) && !part.Any(ch => !char.IsDigit(ch) && ch != '-')) && parts[2].Trim().Length != 0;
        }
        var saved = CultureInfo.CurrentCulture;
        try
        {
            foreach (var culture in new[] {"en-US", "pt-BR", "sv-SE"})
            {
                CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(culture);
                foreach (string? warp in new string?[] {null,"","1 2 Farm 3 4","-1 02 Town -2147483648 2147483647",
                    "1 2  3 4","1  2 Farm 3 4","1 2 Farm +3 4","1 2 Farm 2147483648 4","1 2 \t 3 4","1 2 Farm 3 4 ",
                    "1 2 Farm 3 4\n","1 2 Farm ٣ 4","1 2 Maps/Farm 3 4","1 2 Farm --3 4"})
                    Check(CpVisualOps.ValidWarp(warp) == Original(warp), "warp parity: " + warp);
            }
        }
        finally { CultureInfo.CurrentCulture = saved; }

        var cache = new CpTilesheetCache();
        cache.Add("Maps/a.png", "a"); cache.Add("Maps/A.png", "A");
        Check(cache.TryGet("Maps/a.png", out var a) && a == "a" &&
            cache.TryGet("Maps/A.png", out var b) && b == "A", "exact ordinal input keys");
        cache.Add(new string('x', CpTilesheetCache.MaxChars + 1), "x");
        Check(cache.Count == 2, "oversized key bypass");
        for (int i = 0; i < CpTilesheetCache.MaxEntries * 2; i++) cache.Add("key" + i, "value" + i);
        Check(cache.Count <= CpTilesheetCache.MaxEntries && cache.TryGet("key1023", out var v) && v == "value1023", "bounded cache");
        cache.Clear(); Check(cache.Count == 0, "clear on stop");
        Console.WriteLine("CP06 texture and map optimization contracts passed.");
    }
}
