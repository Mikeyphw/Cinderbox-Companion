using System.Reflection;

namespace CinderboxConsoleBridge;

// Bind only the observed Cinderbox ABI, not any of the optional input mods.
// All callbacks are dispatched by the game's input loop; keyboard completion
// is polled independently by the menu on the game update thread.
internal sealed class NativeMobileInput : IDisposable
{
    private const string Zone = "Mikeyphw.CinderboxConsoleBridge.NativeConsole";
    private const BindingFlags Static = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static;
    private readonly NativeConsoleGraphics gfx;
    private readonly Action<string> report;
    private readonly List<(EventInfo Event, Delegate Handler)> handlers = [];
    private readonly MethodInfo? show, setZone, removeZone, addPre, removePre;
    private Func<bool>? pre;
    private UiRect? zone;
    private bool zoneFailed, preFailed;
    internal bool Direct { get; private set; }
    internal bool Keyboard => show != null && !KeyboardFailed;
    internal bool KeyboardFailed { get; private set; }
    internal bool Mobile { get; }

    internal NativeMobileInput(NativeConsoleGraphics gfx, Action<string> report, bool? mobileOverride = null)
    {
        this.gfx = gfx; this.report = report;
        var joypad = Find("Cinderbox.Game.Mobile.VirtualJoypad") ?? Find("StardewValley.Mobile.VirtualJoypad");
        Mobile = mobileOverride ?? (joypad != null || OperatingSystem.IsAndroid());
        if (!Mobile) return;
        var keyboard = gfx.SpriteBatch.Assembly.GetType("Microsoft.Xna.Framework.Input.KeyboardInput");
        var candidate = Method(keyboard, "Show", typeof(string), typeof(string), typeof(string), typeof(bool));
        if (candidate != null && typeof(Task<string>).IsAssignableFrom(candidate.ReturnType)) show = candidate;
        setZone = Method(joypad, "SetUIExclusionZone", typeof(string), gfx.Rectangle, typeof(bool))
            ?? Method(joypad, "SetUIExclusionZone", typeof(string), gfx.Rectangle);
        removeZone = Method(joypad, "RemoveUIExclusionZone", typeof(string));
        var hook = Find("Cinderbox.Game.Mobile.Hooks.MobileInputHook");
        addPre = Method(hook, "AddSimplePreInputHandler", typeof(Func<bool>));
        removePre = Method(hook, "RemoveSimplePreInputHandler", typeof(Func<bool>));
    }

    private static Type? Find(string name) => AppDomain.CurrentDomain.GetAssemblies()
        .Select(a => a.GetType(name, false)).FirstOrDefault(t => t != null);
    private static MethodInfo? Method(Type? type, string name, params Type[] args) =>
        type?.GetMethod(name, Static, null, args, null);

    internal void Bind(Action<int,int> began, Action<int,int,int> held, Action<int,int,int> ended)
    {
        if (!Mobile || Direct) return;
        var t = Find("Cinderbox.Game.Input.DirectTouchEvents");
        if (t == null) return;
        try
        {
            void Add(string name, Delegate callback)
            {
                var e = t.GetEvent(name, Static);
                if (e?.EventHandlerType != callback.GetType() || e.GetAddMethod(true)?.IsStatic != true
                    || e.GetRemoveMethod(true)?.IsStatic != true) throw new MissingMemberException(name);
                e.AddEventHandler(null, callback);
                handlers.Add((e, callback));
            }
            Add("Began", began); Add("Held", held); Add("Ended", ended);
            Direct = true;
        }
        catch { Unbind(); report("native_direct_touch_unavailable"); }
    }

    internal Task<string>? Edit(string text)
    {
        if (!Keyboard) return null;
        try
        {
            if (show!.Invoke(null, ["SMAPI Console", "Command", text, false]) is Task<string> task) return task;
        }
        catch { }
        FailKeyboard();
        return null;
    }

    internal void FailKeyboard()
    {
        KeyboardFailed = true;
        report("native_keyboard_unavailable");
    }

    internal void UpdateZone(UiRect ui, Func<bool> consume)
    {
        if (!Mobile) return;
        // Do not register a handler unless the runtime also supports removal.
        // A named exclusion alone is safe on runtimes with add-only hooks.
        if (!preFailed && pre == null && addPre != null && removePre != null)
        {
            try { addPre.Invoke(null, [consume]); pre = consume; }
            catch { preFailed = true; report("native_pre_input_unavailable"); }
        }
        if (zoneFailed || setZone == null || removeZone == null) return;
        // A full-screen raw-coordinate zone blocks the virtual joypad at all UI scales.
        var raw = gfx.RawRect(ui);
        if (zone == raw) return;
        try
        {
            var rect = Activator.CreateInstance(gfx.Rectangle, raw.X, raw.Y, raw.W, raw.H);
            setZone.Invoke(null, setZone.GetParameters().Length == 3 ? [Zone, rect, true] : [Zone, rect]);
            zone = raw;
        }
        catch { zoneFailed = true; report("native_exclusion_unavailable"); ClearZone(); }
    }

    internal void ClearZone()
    {
        if (pre != null)
        {
            try { removePre?.Invoke(null, [pre]); pre = null; }
            catch { report("native_pre_input_release_failed"); }
        }
        if (zone != null || zoneFailed)
        {
            try { removeZone?.Invoke(null, [Zone]); }
            catch { report("native_exclusion_release_failed"); }
            zone = null;
        }
    }

    private void Unbind()
    {
        Direct = false;
        foreach (var (e, handler) in handlers)
            try { e.RemoveEventHandler(null, handler); } catch { report("native_direct_touch_release_failed"); }
        handlers.Clear();
    }

    public void Dispose() { ClearZone(); Unbind(); }
}
