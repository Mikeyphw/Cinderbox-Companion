using System.Reflection;

namespace CinderboxConsoleBridge;

// Optional Cinderbox ABI, verified against the bundled mobile mods. Never load or
// reference their assemblies; if the runtime API is missing, keep native menu input.
internal sealed class NativeMobileInput : IDisposable
{
    private const string ZoneId = "Mikeyphw.CinderboxConsoleBridge.NativeConsole";
    private const BindingFlags Static = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static;
    internal enum Phase { Began, Held, Ended }
    internal readonly record struct Touch(Phase Phase, int X, int Y);
    private readonly object gate = new();
    private readonly List<Touch> events = [];
    private readonly List<(EventInfo Event, Delegate Handler)> subscriptions = [];
    private readonly Action<string> report;
    private readonly Type rectangle;
    private readonly MethodInfo? keyboard, setZone, removeZone;
    private bool keyboardFailed, disposed, capture, zoneInstalled, zoneMayExist, touchFailed;
    private UiRect rawZone;
    private float scale = 1;
    private long lastTouch = long.MinValue;
    private int lastX, lastY, firstX, firstY;
    private bool ambiguous;
    private Task<string>? pendingKeyboard;
    private object? keyboardOwner;
    private bool acceptKeyboard;

    internal NativeMobileInput(Type rectangle, Action<string> report, bool enabled = true)
    {
        this.rectangle = rectangle; this.report = report;
        if (!enabled) return;
        var joypad = Find("Cinderbox.Game.Mobile.VirtualJoypad");
        if (joypad == null) return; // Desktop MonoGame may also expose KeyboardInput.
        var input = rectangle.Assembly.GetType("Microsoft.Xna.Framework.Input.KeyboardInput");
        keyboard = input?.GetMethod("Show", Static, null, [typeof(string), typeof(string), typeof(string), typeof(bool)], null);
        if (keyboard?.ReturnType != typeof(Task<string>)) keyboard = null;
        setZone = joypad.GetMethod("SetUIExclusionZone", Static, null, [typeof(string), rectangle, typeof(bool)], null)
            ?? joypad.GetMethod("SetUIExclusionZone", Static, null, [typeof(string), rectangle], null);
        removeZone = joypad.GetMethod("RemoveUIExclusionZone", Static, null, [typeof(string)], null);
        var direct = joypad.Assembly.GetType("Cinderbox.Game.Input.DirectTouchEvents");
        if (direct == null || setZone == null || removeZone == null) return;
        try
        {
            Bind(direct, "Began", (Action<int,int>)((x,y) => Receive(Phase.Began,x,y)));
            Bind(direct, "Held", (Action<int,int,int>)((x,y,_) => Receive(Phase.Held,x,y)));
            Bind(direct, "Ended", (Action<int,int,int>)((x,y,_) => Receive(Phase.Ended,x,y)));
        }
        catch { Detach(); report("native_direct_touch_unavailable"); }
    }

    private static Type? Find(string name)
    {
        foreach (var assembly in AppDomain.CurrentDomain.GetAssemblies())
            try { if (assembly.GetType(name) is { } type) return type; } catch { }
        return null;
    }
    private void Bind(Type type, string name, Delegate handler)
    {
        var e = type.GetEvent(name, Static);
        if (e?.EventHandlerType != handler.GetType() || e.GetAddMethod(true)?.IsStatic != true || e.GetRemoveMethod(true)?.IsStatic != true)
            throw new MissingMemberException(name);
        e.AddEventHandler(null, handler); subscriptions.Add((e, handler));
    }
    private void Detach()
    {
        foreach (var item in subscriptions)
            try { item.Event.RemoveEventHandler(null, item.Handler); } catch { }
        subscriptions.Clear();
    }
    internal bool KeyboardAvailable => keyboard != null && !keyboardFailed && !disposed;
    internal bool KeyboardPending => pendingKeyboard != null;
    internal bool DirectAvailable => subscriptions.Count == 3 && !touchFailed && !disposed;
    internal bool ZoneActive { get { lock (gate) return zoneInstalled; } }

    internal bool ShowKeyboard(object owner, string initial)
    {
        if (!KeyboardAvailable || pendingKeyboard != null) return false;
        try
        {
            pendingKeyboard = keyboard!.Invoke(null, ["SMAPI command", "Enter a command", initial, false]) as Task<string>
                ?? throw new InvalidOperationException();
            keyboardOwner = owner; acceptKeyboard = true; return true;
        }
        catch { keyboardFailed = true; report("native_keyboard_failed"); return false; }
    }
    // Only the game thread reads completed results. Null/cancel preserves draft;
    // an obsolete dialog can never populate a newly opened console.
    internal bool PollKeyboard(object? owner, out string? result)
    {
        result = null;
        if (pendingKeyboard is not { IsCompleted: true } task) return false;
        bool accept = acceptKeyboard && ReferenceEquals(owner, keyboardOwner);
        pendingKeyboard = null; keyboardOwner = null; acceptKeyboard = false;
        if (task.IsFaulted) { _ = task.Exception; keyboardFailed = true; report("native_keyboard_failed"); }
        else if (task.IsCompletedSuccessfully && accept) result = task.Result;
        return true;
    }
    internal void InvalidateKeyboard() { acceptKeyboard = false; keyboardOwner = null; }

    internal static (int X, int Y) ToUi(int x, int y, float scale) => ((int)(x / scale), (int)(y / scale));
    internal static UiRect ToRaw(UiRect box, float scale)
    {
        int x = (int)Math.Floor(box.X * scale), y = (int)Math.Floor(box.Y * scale);
        return new(x, y, (int)Math.Ceiling(box.Right * scale) - x, (int)Math.Ceiling(box.Bottom * scale) - y);
    }
    // The bundled toolbar publishes UI-space rectangles with the third flag true.
    // Raw coordinates are used only for capture and converted before hit-testing.
    internal void UpdateZone(UiRect ui, float uiScale)
    {
        if (!DirectAvailable || ui.W <= 0 || ui.H <= 0 || !float.IsFinite(uiScale) || uiScale <= 0) { ClearZone(); return; }
        var raw = ToRaw(ui, uiScale);
        lock (gate)
        {
            if (zoneInstalled && raw == rawZone && scale == uiScale) return;
            try
            {
                var box = Activator.CreateInstance(rectangle, ui.X, ui.Y, ui.W, ui.H)!;
                zoneMayExist = true;
                setZone!.Invoke(null, setZone.GetParameters().Length == 3 ? [ZoneId, box, true] : [ZoneId, box]);
                zoneInstalled = true; rawZone = raw; scale = uiScale;
                capture = ambiguous = false; events.Clear();
            }
            catch { touchFailed = true; ClearZone(); report("native_touch_zone_failed"); }
        }
    }
    internal void ClearZone()
    {
        lock (gate)
        {
            // Even an interrupted Set may have installed a zone. Retry removal
            // on subsequent lifecycle calls if removal fails.
            if (zoneMayExist)
            {
                try { removeZone?.Invoke(null, [ZoneId]); zoneInstalled = zoneMayExist = false; }
                catch { zoneInstalled = false; touchFailed = true; report("native_touch_zone_remove_failed"); }
            }
            rawZone = default; capture = ambiguous = false; events.Clear();
        }
    }
    private void Receive(Phase phase, int x, int y)
    {
        lock (gate)
        {
            if (disposed || !zoneInstalled || touchFailed) return;
            if (phase == Phase.Began)
            {
                if (capture) { ambiguous = true; events.Clear(); }
                else { if (!rawZone.Contains(x,y)) return; capture = true; ambiguous = false; }
            }
            else if (!capture) return;
            var point = ToUi(x,y,scale);
            if (phase == Phase.Began) { firstX = point.X; firstY = point.Y; }
            lastX = point.X; lastY = point.Y; lastTouch = Environment.TickCount64;
            if (!ambiguous)
            {
                // Coalesce adjacent moves; event traffic is bounded even if the game stalls.
                var touch = new Touch(phase, point.X, point.Y);
                if (phase == Phase.Held && events.Count > 0 && events[^1].Phase == Phase.Held) events[^1] = touch;
                else if (events.Count < 64) events.Add(touch);
                else { events.Clear(); ambiguous = true; }
            }
            if (phase == Phase.Ended) { capture = false; ambiguous = false; }
        }
    }
    internal Touch[] Drain()
    {
        lock (gate)
        {
            if (events.Count == 0) return [];
            var copy = events.ToArray(); events.Clear(); return copy;
        }
    }
    internal bool MouseDuplicate(int x, int y)
    {
        lock (gate)
            return lastTouch != long.MinValue && (capture || Environment.TickCount64 - lastTouch <= 180
                || (Environment.TickCount64 - lastTouch <= 300
                    && ((Math.Abs((long)x-lastX) <= 48 && Math.Abs((long)y-lastY) <= 48)
                        || (Math.Abs((long)x-firstX) <= 48 && Math.Abs((long)y-firstY) <= 48))));
    }
    public void Dispose()
    {
        disposed = true; InvalidateKeyboard(); ClearZone(); Detach();
        // Observe faults from an abandoned platform dialog without touching UI.
        if (pendingKeyboard is { } task) _ = task.ContinueWith(t => { _ = t.Exception; }, TaskContinuationOptions.OnlyOnFaulted);
        pendingKeyboard = null;
    }
}
