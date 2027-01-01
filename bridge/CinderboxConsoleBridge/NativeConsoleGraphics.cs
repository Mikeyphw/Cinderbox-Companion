using System.Reflection;

namespace CinderboxConsoleBridge;

internal readonly record struct UiRect(int X, int Y, int W, int H)
{
    internal int Right => X + W;
    internal int Bottom => Y + H;
    internal bool Contains(int x, int y) => x >= X && x < Right && y >= Y && y < Bottom;
    internal bool Overlaps(UiRect other) => X < other.Right && Right > other.X && Y < other.Bottom && Bottom > other.Y;
}

// Exact loaded game/XNA members, resolved once. No game references are shipped.
internal sealed class NativeConsoleGraphics : IDisposable
{
    internal const BindingFlags All = BindingFlags.Instance | BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
    private readonly Type game, rect, color, vec;
    private readonly MemberInfo viewport, font, pixel;
    private readonly MethodInfo fill, text, measure, mouseX, mouseY;
    private readonly MethodInfo? spriteDraw, loadTexture;
    private readonly PropertyInfo? deviceProperty;
    private object? entryTexture, entryDevice;
    private bool entryAttempted;
    internal const int EntryWidth = 81, EntryHeight = 75;
    internal const string EntryResource = "CinderboxConsoleBridge.Assets.keybindings-button.png";
    internal readonly Type SpriteBatch, Keys, Buttons, Rectangle;
    private readonly Dictionary<string, object> colors = [];
    private object? cachedFont;
    private HashSet<char>? glyphs;
    private int fontHeight;
    private readonly Dictionary<(Type, string), MemberInfo> members = [];
    private readonly Dictionary<Type, MethodInfo?> mouseDraw = [];

    internal NativeConsoleGraphics(Type game, Type spriteBatch)
    {
        this.game = game; SpriteBatch = spriteBatch;
        var xna = spriteBatch.Assembly;
        rect = Rectangle = xna.GetType("Microsoft.Xna.Framework.Rectangle", true)!;
        color = xna.GetType("Microsoft.Xna.Framework.Color", true)!;
        vec = xna.GetType("Microsoft.Xna.Framework.Vector2", true)!;
        Keys = xna.GetType("Microsoft.Xna.Framework.Input.Keys", true)!;
        Buttons = xna.GetType("Microsoft.Xna.Framework.Input.Buttons", true)!;
        var tex = xna.GetType("Microsoft.Xna.Framework.Graphics.Texture2D", true)!;
        var spriteFont = xna.GetType("Microsoft.Xna.Framework.Graphics.SpriteFont", true)!;
        viewport = Member(game, "uiViewport");
        font = Member(game, "smallFont");
        pixel = Member(game, "staminaRect");
        fill = spriteBatch.GetMethod("Draw", [tex, rect, color]) ?? throw new MissingMethodException("Draw");
        text = spriteBatch.GetMethod("DrawString", [spriteFont, typeof(string), vec, color]) ?? throw new MissingMethodException("DrawString");
        measure = spriteFont.GetMethod("MeasureString", [typeof(string)]) ?? throw new MissingMethodException("MeasureString");
        mouseX = MouseMethod("getMouseX"); mouseY = MouseMethod("getMouseY");
        // Optional art path. A changed graphics ABI must never disable the console.
        deviceProperty = spriteBatch.GetProperty("GraphicsDevice", All);
        if (deviceProperty != null)
            loadTexture = tex.GetMethod("FromStream", BindingFlags.Public | BindingFlags.Static, null,
                [deviceProperty.PropertyType, typeof(Stream)], null);
        spriteDraw = spriteBatch.GetMethod("Draw", [tex, rect, typeof(Nullable<>).MakeGenericType(rect), color]);
    }

    internal bool EntryAvailable(object batch)
    {
        if (loadTexture == null || spriteDraw == null || deviceProperty == null) return false;
        try
        {
            var device = deviceProperty.GetValue(batch);
            if (device == null) return false;
            if (!ReferenceEquals(device, entryDevice))
            {
                DisposeTexture();
                entryDevice = device; entryAttempted = false;
            }
            if (!entryAttempted)
            {
                entryAttempted = true;
                using var stream = typeof(NativeConsoleGraphics).Assembly.GetManifestResourceStream(EntryResource);
                if (stream == null) return false;
                entryTexture = loadTexture.Invoke(null, [device, stream]);
                if (entryTexture == null || Number(entryTexture,"Width") != 2*EntryWidth
                    || Number(entryTexture,"Height") != EntryHeight)
                    DisposeTexture();
            }
            return entryTexture != null;
        }
        catch { DisposeTexture(); return false; }
    }

    internal bool DrawEntry(object batch, UiRect box, bool pressed)
    {
        if (!EntryAvailable(batch)) return false;
        try
        {
            var destination = Activator.CreateInstance(rect, box.X, box.Y, box.W, box.H);
            var source = Activator.CreateInstance(rect, pressed ? EntryWidth : 0, 0, EntryWidth, EntryHeight);
            // White tint preserves the supplied pixels. Destination and hitbox are identical.
            spriteDraw!.Invoke(batch, [entryTexture, destination, source, Paint("white")]);
            return true;
        }
        catch { DisposeTexture(); return false; }
    }

    private void DisposeTexture()
    {
        try { (entryTexture as IDisposable)?.Dispose(); } catch { }
        entryTexture = null;
    }
    public void Dispose() { DisposeTexture(); entryDevice = null; }

    private MethodInfo MouseMethod(string name) => game.GetMethods(All)
        .Where(m => m.Name == name && m.IsStatic && m.ReturnType == typeof(int))
        .Where(m => m.GetParameters().Length == 1 && m.GetParameters()[0].ParameterType == typeof(bool)
            || m.GetParameters().All(p => p.IsOptional))
        .OrderByDescending(m => m.GetParameters().Length == 1 && m.GetParameters()[0].ParameterType == typeof(bool))
        .First();
    private static int Mouse(MethodInfo m) => (int)m.Invoke(null,
        m.GetParameters().Length == 1 && m.GetParameters()[0].ParameterType == typeof(bool)
            ? [true] : m.GetParameters().Select(_ => Type.Missing).ToArray())!;
    internal (int X, int Y) Cursor() => (Mouse(mouseX), Mouse(mouseY));
    // RenderedActiveMenu is after the game's original cursor draw. Repaint
    // through the game's own menu method (same texture, scale and position).
    internal void DrawCursor(object owner, object batch)
    {
        var type = owner.GetType();
        if (!mouseDraw.TryGetValue(type, out var method))
        {
            method = type.GetMethods(All).FirstOrDefault(m => m.Name == "drawMouse" && !m.IsStatic
                && m.GetParameters().Length > 0 && m.GetParameters()[0].ParameterType == SpriteBatch
                && m.GetParameters().Skip(1).All(p => p.IsOptional));
            mouseDraw[type] = method;
        }
        if (method != null)
            method.Invoke(owner, new[] { batch }.Concat(method.GetParameters().Skip(1).Select(_ => Type.Missing)).ToArray());
    }
    internal UiRect View()
    {
        var v = Get(viewport, null)!;
        return new(0, 0, Number(v, "Width"), Number(v, "Height"));
    }

    internal double UiScale()
    {
        try
        {
            var options = Get(Member(game, "options"), null);
            var scale = options == null ? 1 : Convert.ToDouble(Value(options, "uiScale"));
            return double.IsFinite(scale) && scale > 0 && scale <= 10 ? scale : 1;
        }
        catch { return 1; }
    }
    internal (int X, int Y) Touch(int x, int y)
    {
        double scale = UiScale();
        return ((int)(x / scale), (int)(y / scale));
    }
    internal UiRect RawRect(UiRect box)
    {
        double scale = UiScale();
        return new((int)Math.Floor(box.X * scale), (int)Math.Floor(box.Y * scale),
            (int)Math.Ceiling(box.W * scale), (int)Math.Ceiling(box.H * scale));
    }

    internal MemberInfo Member(Type type, string name)
    {
        if (!members.TryGetValue((type, name), out var value))
        {
            value = (MemberInfo?)type.GetField(name, All) ?? type.GetProperty(name, All) ?? throw new MissingMemberException(type.FullName, name);
            members[(type, name)] = value;
        }
        return value;
    }
    internal static object? Get(MemberInfo member, object? obj) => member switch
    { FieldInfo f => f.GetValue(obj), PropertyInfo p => p.GetValue(obj), _ => throw new InvalidOperationException() };
    internal static void Set(MemberInfo member, object? obj, object? value)
    {
        if (member is FieldInfo f) f.SetValue(obj, value);
        else if (member is PropertyInfo p) p.SetValue(obj, value);
        else throw new InvalidOperationException();
    }
    internal object? Value(object obj, string name) => Get(Member(obj.GetType(), name), obj);
    private int Number(object obj, string name) => Convert.ToInt32(Value(obj, name));
    internal UiRect Bounds(object value) => new(Number(value, "X"), Number(value, "Y"), Number(value, "Width"), Number(value, "Height"));

    private object Paint(string name)
    {
        if (!colors.TryGetValue(name, out var c))
        {
            (int r, int g, int b, int a) = name switch
            {
                "backdrop" => (9, 12, 18, 205), "panel" => (30, 35, 45, 255), "row" => (48, 56, 70, 255),
                "focus" => (55, 108, 120, 255), "border" => (94, 124, 132, 255), "muted" => (177, 192, 201, 255),
                "accent" => (157, 230, 210, 255), "white" => (255, 255, 255, 255), _ => (245, 248, 250, 255)
            };
            c = Activator.CreateInstance(color, r, g, b, a)!; colors[name] = c;
        }
        return c;
    }
    internal void Fill(object batch, UiRect box, string paint)
    {
        if (box.W <= 0 || box.H <= 0) return;
        fill.Invoke(batch, [Get(pixel, null), Activator.CreateInstance(rect, box.X, box.Y, box.W, box.H), Paint(paint)]);
    }
    private object Font()
    {
        var current = Get(font, null) ?? throw new InvalidOperationException("font unavailable");
        if (!ReferenceEquals(current, cachedFont))
        {
            cachedFont = current;
            glyphs = Value(current, "Characters") is IEnumerable<char> chars ? chars.ToHashSet() : null;
            fontHeight = Math.Max(18, (int)Math.Ceiling(Convert.ToDouble(Value(measure.Invoke(current, ["Ag"])!, "Y"))));
        }
        return current;
    }
    private string Safe(string s)
    {
        Font();
        return glyphs == null ? s : new(s.Select(c => glyphs.Contains(c) ? c : glyphs.Contains('?') ? '?' : ' ').ToArray());
    }
    internal int FontHeight { get { Font(); return fontHeight; } }
    internal int Width(string s) => (int)Math.Ceiling(Convert.ToDouble(Value(measure.Invoke(Font(), [Safe(s)])!, "X")));
    internal string Fit(string text, int width, bool tail = false)
    {
        text = Safe(text);
        if (Width(text) <= width) return text;
        if (width < Width("...")) return "";
        int lo = 0, hi = text.Length;
        while (lo < hi)
        {
            int mid = (lo + hi + 1) / 2;
            string candidate = tail ? "..." + text[^mid..] : text[..mid] + "...";
            if (Width(candidate) <= width) lo = mid; else hi = mid - 1;
        }
        return tail ? "..." + text[^lo..] : text[..lo] + "...";
    }
    internal void Text(object batch, string value, int x, int y, int maxWidth, string paint = "text", bool tail = false)
    {
        if (maxWidth <= 0) return;
        text.Invoke(batch, [Font(), Fit(value, maxWidth, tail), Activator.CreateInstance(vec, (float)x, (float)y), Paint(paint)]);
    }
}
