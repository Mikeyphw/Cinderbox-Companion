using System.Collections;
using System.Reflection;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxConsoleBridge;

internal sealed class NativeConsoleRuntime : IDisposable
{
    private readonly IModHelper helper;
    private readonly CommandExecution? execution;
    private readonly Func<IEnumerable<string>> catalog;
    private readonly Func<string> diagnostics;
    private readonly Action<string> status;
    private readonly NativeConsoleGraphics gfx;
    private readonly NativeMobileInput mobile;
    private Task<string>? keyboardTask;
    private object? keyboardOwner;
    private bool KeyboardBusy => keyboardTask != null && keyboardOwner != null && ReferenceEquals(keyboardOwner, menu);
    private bool NativeEditorAvailable => mobile.Keyboard && (keyboardTask == null || KeyboardBusy);
    private UiRect outputBox;
    private object? touchOwner;
    private bool touching, dragged, touchOutput;
    private int touchX, touchY, touchLastY, touchRemainder;
    private long inputFrame;
    private sealed record PointerClick(object Owner, int X, int Y, long Frame);
    private readonly List<PointerClick> pendingMouse = [];
    private PointerClick? lastDirect, lastOpening;
    private object? mouseEntryOwner, hoverOwner;
    private long hoverSince, touchSince;
    private const string EntryLabel = "SMAPI Console";
    private readonly Type nativeType, titleType, gameMenuType;
    private readonly MemberInfo activeMenu, subMenu;
    private readonly PropertyInfo batchProperty;
    private readonly string? logPath;
    private readonly NativeConsoleModel model = new();
    private readonly List<Control> controls = [];
    private sealed record Control(UiRect Box, string Label, Action Action);
    private object? menu, parent, buttonOwner;
    private bool titleSession, showLog, keyboard = true, shift, disposed;
    private readonly HashSet<string> reported = [];
    private void Report(string code) { if (reported.Add(code)) status(code); }
    private UiRect openButton;
    private int focus, scroll;
    private long lastRead;
    private Task<NativeConsoleLog.Snapshot>? readTask;
    private NativeConsoleLog.Snapshot log = new([], "Live log not yet read.");
    internal bool IsOpen { get { try { return menu != null && OwnsMenu(); } catch { return false; } } }
    internal bool Ready => !disposed;

    internal NativeConsoleRuntime(IModHelper helper, Assembly smapi, CommandExecution? execution,
        Func<IEnumerable<string>> catalog, Func<string> diagnostics, Action<string> status, bool? mobileOverride = null)
    {
        this.helper = helper; this.execution = execution; this.catalog = catalog; this.diagnostics = diagnostics; this.status = status;
        var gameAssembly = smapi.GetType("StardewModdingAPI.Framework.SChatBox", true)!.BaseType!.Assembly;
        var game = gameAssembly.GetType("StardewValley.Game1", true)!;
        var menuType = gameAssembly.GetType("StardewValley.Menus.IClickableMenu", true)!;
        titleType = gameAssembly.GetType("StardewValley.Menus.TitleMenu", true)!;
        gameMenuType = gameAssembly.GetType("StardewValley.Menus.GameMenu", true)!;
        batchProperty = typeof(RenderedActiveMenuEventArgs).GetProperty("SpriteBatch") ?? throw new MissingMemberException("SpriteBatch");
        gfx = new(game, batchProperty.PropertyType);
        mobile = new(gfx, Report, mobileOverride);
        activeMenu = gfx.Member(game, "activeClickableMenu");
        subMenu = gfx.Member(titleType, "subMenu");
        nativeType = NativeMenuFactory.Build(menuType, gfx.SpriteBatch, gfx.Keys, gfx.Buttons, gfx.Rectangle);
        logPath = NativeConsoleLog.Resolve(smapi);
        model.Add("Local SMAPI console. Type help to discover commands.");
        helper.Events.Display.RenderedActiveMenu += RenderButton;
        try
        {
            helper.Events.Input.ButtonPressed += Input;
            helper.Events.Input.ButtonReleased += InputReleased;
            helper.Events.GameLoop.UpdateTicked += Tick;
            helper.Events.GameLoop.ReturnedToTitle += Returned;
            mobile.Bind(TouchBegan, TouchHeld, TouchEnded);
        }
        catch { Dispose(); throw; }
    }

    private object? Active => NativeConsoleGraphics.Get(activeMenu, null);
    private object? Sub => NativeConsoleGraphics.Get(subMenu, null);
    private bool OwnsMenu() => menu != null && (titleSession ? ReferenceEquals(Active, parent) && ReferenceEquals(Sub, menu) : ReferenceEquals(Active, menu));

    private bool TitleReady(object? value)
    {
        if (value == null || !titleType.IsInstanceOfType(value) || Sub != null) return false;
        return gfx.Value(value, "isTransitioningButtons") is false && gfx.Value(value, "titleInPosition") is true
            && Convert.ToInt32(gfx.Value(value, "buttonsToShow")) >= 4;
    }

    private bool CanOpen(object? value) => Context.ScreenId == 0 &&
        (TitleReady(value) || (Context.IsWorldReady && (value == null ? Context.IsPlayerFree : gameMenuType.IsInstanceOfType(value))));

    private void RenderButton(object? sender, RenderedActiveMenuEventArgs e)
    {
        openButton = default; buttonOwner = null;
        if (disposed || menu != null || Context.ScreenId != 0) return;
        try
        {
            var owner = Active;
            if (owner == null || !CanOpen(owner)) return;
            var view = gfx.View();
            var batch = batchProperty.GetValue(e)!;
            bool sprite = gfx.EntryAvailable(batch);
            int width = sprite ? NativeConsoleGraphics.EntryWidth : gfx.Width(EntryLabel) + 28;
            int height = sprite ? NativeConsoleGraphics.EntryHeight : Math.Max(mobile.Mobile ? 48 : 0, gfx.FontHeight + 16);
            if (view.W < width + 24 || view.H < height + 24) return;
            // Use a corner, not G-Core's central Settings position. Never overlap
            // native title buttons. In a pause menu prefer a free outer margin.
            var candidates = new[] { new UiRect(12, 12, width, height), new UiRect(view.W-width-12, 12, width, height),
                new UiRect(12, view.H-height-12, width, height), new UiRect(view.W-width-12, view.H-height-12, width, height) };
            var occupied = new List<UiRect>();
            if (titleType.IsInstanceOfType(owner) && gfx.Value(owner, "buttons") is IEnumerable list)
            {
                foreach (var b in list) if (b != null && gfx.Value(b, "bounds") is { } bounds) occupied.Add(gfx.Bounds(bounds));
            }
            else if (gameMenuType.IsInstanceOfType(owner))
                occupied.Add(new(Convert.ToInt32(gfx.Value(owner, "xPositionOnScreen")), Convert.ToInt32(gfx.Value(owner, "yPositionOnScreen")),
                    Convert.ToInt32(gfx.Value(owner, "width")), Convert.ToInt32(gfx.Value(owner, "height"))));
            var box = candidates.FirstOrDefault(c => !occupied.Any(c.Overlaps));
            // On compact pause screens reserve the lower left corner; F8 and
            // right-stick also work if another mod covers that corner.
            if (box.W == 0 && gameMenuType.IsInstanceOfType(owner)) box = candidates[2];
            if (box.W == 0) return;
            var (x, y) = gfx.Cursor();
            bool hover = box.Contains(x, y);
            bool directPressed = touching && !dragged && ReferenceEquals(touchOwner, owner);
            bool pressed = directPressed || (ReferenceEquals(mouseEntryOwner, owner) && hover);
            if (!sprite || !gfx.DrawEntry(batch, box, pressed))
                DrawButton(batch, box, sprite ? "Console" : EntryLabel, pressed || hover);
            openButton = box; buttonOwner = owner;

            long now = Environment.TickCount64;
            if (hover)
            {
                if (!ReferenceEquals(hoverOwner, owner)) { hoverOwner = owner; hoverSince = now; }
            }
            else { hoverOwner = null; hoverSince = 0; }
            if ((hover && now-hoverSince >= 450) || (directPressed && now-touchSince >= 450))
                DrawEntryTooltip(batch, box, view);
            // This event runs after vanilla's cursor; keep it above our added button.
            try { gfx.DrawCursor(owner, batch); } catch { Report("native_cursor_draw_failed"); }
        }
        catch { openButton = default; buttonOwner = null; Report("native_button_draw_failed"); }
    }

    private void DrawEntryTooltip(object batch, UiRect box, UiRect view)
    {
        int width = Math.Min(view.W-12, gfx.Width(EntryLabel)+20), height = gfx.FontHeight+12;
        int x = Math.Clamp(box.X, 6, Math.Max(6, view.W-width-6));
        int y = box.Bottom+6+height <= view.H ? box.Bottom+6 : Math.Max(0, box.Y-height-6);
        gfx.Fill(batch, new(x,y,width,height), "panel");
        gfx.Text(batch, EntryLabel, x+10,y+6,width-20);
    }

    private void InputReleased(object? sender, ButtonReleasedEventArgs e)
    {
        if (disposed || Context.ScreenId != 0 || e.Button != SButton.MouseLeft) return;
        try { CompleteMouseEntry(); }
        catch { mouseEntryOwner = null; Report("native_console_open_failed"); }
    }

    private void CompleteMouseEntry()
    {
        var owner = mouseEntryOwner;
        mouseEntryOwner = null;
        if (owner == null || menu != null || !ReferenceEquals(owner,Active)
            || !ReferenceEquals(owner,buttonOwner) || !CanOpen(owner)) return;
        var (x,y) = gfx.Cursor();
        if (!openButton.Contains(x,y)) return;
        Open(owner);
        if (menu != null) lastOpening = new(menu,x,y,inputFrame);
    }

    private void Input(object? sender, ButtonPressedEventArgs e)
    {
        if (disposed || Context.ScreenId != 0) return;
        try
        {
            if (menu != null)
            {
                if (OwnsMenu() && e.Button == SButton.F8) { helper.Input.Suppress(e.Button); Close(); }
                else if (OwnsMenu() && mobile.Mobile && e.Button == SButton.MouseLeft)
                {
                    var (x,y) = gfx.Cursor();
                    QueueMouse(x,y);
                    helper.Input.Suppress(e.Button);
                }
                return;
            }
            var owner = Active;
            if (!CanOpen(owner)) return;
            bool shortcut = e.Button == SButton.F8 || (e.Button == SButton.RightStick && owner != null);
            if (!shortcut && e.Button == SButton.MouseLeft && ReferenceEquals(owner, buttonOwner))
            {
                var (x, y) = gfx.Cursor();
                shortcut = openButton.Contains(x, y);
                if (shortcut)
                {
                    // Preserve physical mouse support while showing pressed art until
                    // release. Suppress the underlying game's initial click.
                    helper.Input.Suppress(e.Button);
                    mouseEntryOwner = owner;
                    return;
                }
            }
            if (!shortcut) return;
            Open(owner);
            helper.Input.Suppress(e.Button);
        }
        catch { Report("native_console_open_failed"); }
    }

    private void Open(object? owner)
    {
        if (menu != null || !CanOpen(owner)) return;
        titleSession = owner != null && titleType.IsInstanceOfType(owner);
        parent = owner; scroll = focus = 0; controls.Clear(); ResetPointer(); lastRead = 0;
        var v = gfx.View();
        var created = Activator.CreateInstance(nativeType, new object[] { new Action<string, object?[]>(Dispatch), v.X, v.Y, v.W, v.H })!;
        try
        {
            if (titleSession) NativeConsoleGraphics.Set(subMenu, null, created);
            else NativeConsoleGraphics.Set(activeMenu, null, created);
            menu = created;
            mobile.UpdateZone(v, ConsumeTouch);
            openButton = default; buttonOwner = null;
        }
        catch { parent = null; titleSession = false; throw; }
    }

    private void Close()
    {
        if (menu == null) return;
        try
        {
            if (OwnsMenu())
            {
                if (titleSession) NativeConsoleGraphics.Set(subMenu, null, null);
                else NativeConsoleGraphics.Set(activeMenu, null, parent);
            }
        }
        finally
        {
            menu = parent = null; controls.Clear(); openButton = outputBox = default; buttonOwner = null;
            keyboardOwner = null; ResetPointer(); mobile.ClearZone();
        }
    }

    private void Returned(object? sender, ReturnedToTitleEventArgs e) { ResetPointer(); Close(); }

    private void Tick(object? sender, UpdateTickedEventArgs e)
    {
        if (disposed || Context.ScreenId != 0) return;
        inputFrame++;
        // Never read the keyboard result on a worker or apply it to a new menu.
        PollKeyboard();
        if (menu == null)
        {
            try
            {
                // Some mobile bridges omit ButtonReleased. The input state is an
                // independent release fallback, and owner/geometry is revalidated.
                if (mouseEntryOwner != null && (!ReferenceEquals(mouseEntryOwner, Active)
                    || !helper.Input.IsDown(SButton.MouseLeft))) CompleteMouseEntry();
                if (touching && !ReferenceEquals(touchOwner, Active)) ResetTouch();
            }
            catch { mouseEntryOwner = null; Report("native_console_open_failed"); }
            return;
        }
        try
        {
            if (!OwnsMenu()) { Close(); return; }
            FlushMouse();
            if (!OwnsMenu()) return;
            mobile.UpdateZone(gfx.View(), ConsumeTouch);
            if (readTask is { IsCompleted: true })
            {
                if (readTask.IsCompletedSuccessfully && scroll == 0) log = readTask.Result;
                readTask = null;
            }
            // No log IO while the console is closed, on the game thread, or
            // while reading older lines. No unbounded tasks or file reads.
            if (showLog && scroll == 0 && readTask == null && (lastRead == 0 || Environment.TickCount64 - lastRead >= 1000))
            {
                lastRead = Environment.TickCount64;
                readTask = Task.Run(() => NativeConsoleLog.Read(logPath));
            }
        }
        catch { Report("native_console_tick_failed"); Close(); }
    }

    private void Dispatch(string method, object?[] args)
    {
        if (disposed || Context.ScreenId != 0 || !OwnsMenu()) return;
        try
        {
            switch (method)
            {
                case "draw": Draw(args[0]!); break;
                case "receiveLeftClick":
                    // A runtime may expose direct touch and still use a physical mouse.
                    if (!KeyboardBusy)
                    {
                        if (mobile.Mobile) QueueMouse((int)args[0]!, (int)args[1]!);
                        else Tap((int)args[0]!, (int)args[1]!);
                    }
                    break;
                case "receiveScrollWheelAction": Scroll(Math.Sign((int)args[0]!) * 3); break;
                case "receiveKeyPress": if (!KeyboardBusy || args[0]!.ToString() == "Escape") Key(args[0]!.ToString()!); break;
                case "receiveGamePadButton": if (!KeyboardBusy) Pad(args[0]!.ToString()!); break;
                case "gameWindowSizeChanged":
                    var v = gfx.View();
                    NativeConsoleGraphics.Set(gfx.Member(menu!.GetType(), "xPositionOnScreen"), menu, v.X);
                    NativeConsoleGraphics.Set(gfx.Member(menu.GetType(), "yPositionOnScreen"), menu, v.Y);
                    NativeConsoleGraphics.Set(gfx.Member(menu.GetType(), "width"), menu, v.W);
                    NativeConsoleGraphics.Set(gfx.Member(menu.GetType(), "height"), menu, v.H);
                    controls.Clear(); outputBox = default; ResetPointer(); focus = 0; mobile.UpdateZone(v, ConsumeTouch); break;
            }
        }
        catch { Report("native_console_ui_failed"); Close(); }
    }

    // Only consume a real captured touch; never mask all physical mouse
    // input simply because the direct-touch capability exists.
    private bool ConsumeTouch() => !disposed && Context.ScreenId == 0 && mobile.Direct && touching && IsOpen;

    private static bool Near(int a, int b, int x, int y) => Math.Abs((long)a-x) <= 12 && Math.Abs((long)b-y) <= 12;
    private bool Recent(PointerClick? c, int x, int y) => c != null && ReferenceEquals(c.Owner, menu)
        && inputFrame - c.Frame <= 2 && Near(c.X,c.Y,x,y);
    private void QueueMouse(int x, int y)
    {
        if (menu == null || !OwnsMenu() || KeyboardBusy || touching
            || Recent(lastDirect,x,y) || Recent(lastOpening,x,y)) return;
        // SMAPI and a forwarding mod can deliver the same mouse press. Wait
        // one update interval for a possible matching direct-touch begin.
        if (!controls.Any(c => c.Box.Contains(x,y))) return;
        if (pendingMouse.Any(c => ReferenceEquals(c.Owner,menu) && Near(c.X,c.Y,x,y))) return;
        if (pendingMouse.Count < 8) pendingMouse.Add(new(menu,x,y,inputFrame));
    }

    private void FlushMouse()
    {
        foreach (var click in pendingMouse.Where(c => inputFrame-c.Frame >= 2).ToArray())
        {
            pendingMouse.Remove(click);
            if (ReferenceEquals(click.Owner,menu) && OwnsMenu() && !KeyboardBusy && !touching
                && !Recent(lastDirect,click.X,click.Y) && !Recent(lastOpening,click.X,click.Y))
                Tap(click.X,click.Y);
        }
    }

    private void ResetPointer()
    {
        ResetTouch();
        mouseEntryOwner = hoverOwner = null; hoverSince = 0;
        pendingMouse.Clear(); lastDirect = lastOpening = null;
    }

    private void Tap(int x, int y)
    {
        for (int i = 0; i < controls.Count; i++)
            if (controls[i].Box.Contains(x, y)) { focus = i; controls[i].Action(); break; }
    }

    private void ResetTouch()
    {
        touching = dragged = touchOutput = false;
        touchOwner = null; touchRemainder = 0;
    }

    private void TouchBegan(int rawX, int rawY)
    {
        if (disposed || Context.ScreenId != 0 || KeyboardBusy || touching) return;
        try
        {
            var (x, y) = gfx.Touch(rawX, rawY);
            if (Recent(lastOpening,x,y)) return;
            pendingMouse.RemoveAll(c => ReferenceEquals(c.Owner,menu) && Near(c.X,c.Y,x,y));
            var owner = Active;
            if (menu != null ? !OwnsMenu() : !ReferenceEquals(owner, buttonOwner) || !CanOpen(owner) || !openButton.Contains(x, y)) return;
            touching = true; touchSince = Environment.TickCount64; touchOwner = menu ?? owner; touchX = x; touchY = touchLastY = y;
            touchOutput = menu != null && outputBox.Contains(x, y);
        }
        catch { ResetTouch(); Report("native_touch_failed"); }
    }

    private void TouchHeld(int rawX, int rawY, int unused)
    {
        if (!touching || disposed || Context.ScreenId != 0) return;
        try
        {
            var (x, y) = gfx.Touch(rawX, rawY);
            if (Math.Abs(x-touchX) > 10 || Math.Abs(y-touchY) > 10) dragged = true;
            if (touchOutput && ReferenceEquals(touchOwner, menu) && OwnsMenu())
            {
                touchRemainder += y-touchLastY;
                if (!dragged) { touchLastY = y; return; }
                int line = Math.Max(18, gfx.FontHeight);
                int steps = touchRemainder / line;
                if (steps != 0) { Scroll(steps); touchRemainder %= line; }
            }
            touchLastY = y;
        }
        catch { ResetTouch(); Report("native_touch_failed"); }
    }

    private void TouchEnded(int rawX, int rawY, int unused)
    {
        if (!touching || disposed || Context.ScreenId != 0) return;
        try
        {
            TouchHeld(rawX, rawY, unused);
            var (x, y) = gfx.Touch(rawX, rawY);
            var owner = touchOwner; bool tap = touching && !dragged;
            if (menu != null && ReferenceEquals(owner,menu))
            {
                lastDirect = new(menu,x,y,inputFrame);
                pendingMouse.RemoveAll(c => ReferenceEquals(c.Owner,menu)
                    && (Near(c.X,c.Y,touchX,touchY) || Near(c.X,c.Y,x,y)));
            }
            ResetTouch();
            if (!tap || KeyboardBusy) return;
            if (menu != null && ReferenceEquals(owner, menu) && OwnsMenu()) Tap(x, y);
            else if (menu == null && ReferenceEquals(owner, Active) && ReferenceEquals(owner, buttonOwner)
                && openButton.Contains(x, y))
            {
                Open(owner);
                if (menu != null) lastOpening = new(menu,x,y,inputFrame);
            }
        }
        catch { ResetTouch(); Report("native_touch_failed"); }
    }

    private void EditCommand()
    {
        if (KeyboardBusy) return;
        if (NativeEditorAvailable)
        {
            keyboardTask = mobile.Edit(model.Input);
            keyboardOwner = keyboardTask == null ? null : menu;
            if (keyboardTask != null) { ResetTouch(); return; }
        }
        keyboard = true;
    }

    private void PollKeyboard()
    {
        if (keyboardTask is not { IsCompleted: true } task) return;
        var owner = keyboardOwner;
        keyboardTask = null; keyboardOwner = null;
        if (task.IsFaulted) { _ = task.Exception; mobile.FailKeyboard(); keyboard = true; return; }
        if (!task.IsCompletedSuccessfully || owner == null || !ReferenceEquals(owner, menu) || !IsOpen) return;
        if (task.Result is { } value && !model.TryReplace(value)) model.Add("Keyboard input rejected: use a single command up to 1024 characters.");
    }

    private void Submit()
    {
        if (KeyboardBusy) return;
        string command = model.Input.Trim();
        if (!ChatCommandCore.Valid(command)) { model.Add("Invalid, empty, or overlong command."); showLog = false; return; }
        if (execution?.Ready != true) { model.Add("Native command queue unavailable."); showLog = false; return; }
        var owned = menu;
        bool wasTitle = titleSession;
        // The command must still belong to the same primary local menu when
        // executed. Closing or entering another save cancels the pending ticket.
        bool Local() => Context.ScreenId == 0 && ReferenceEquals(owned, menu) && OwnsMenu()
            && (wasTitle ? !Context.IsWorldReady : Context.IsWorldReady);
        if (!Local()) return;
        model.Add("> " + command);
        model.Record(command);
        model.Input = ""; showLog = false; scroll = 0;
        if (execution.Submit(Guid.NewGuid().ToString("N"), "console", command, model.Add, Local))
            model.Add("Queued in SMAPI.");
        else model.Add("Queue unavailable or busy; not retried.");
    }

    private void Scroll(int amount)
    {
        int count = showLog ? log.Lines.Length : model.Activity.Count;
        scroll = Math.Clamp(scroll + amount, 0, Math.Max(0, count - 1));
    }

    private void Key(string key)
    {
        switch (key)
        {
            case "Escape": case "F8": Close(); return;
            case "Enter": Submit(); return;
            case "Back": model.Backspace(); return;
            case "Up": model.Recall(-1); return;
            case "Down": model.Recall(1); return;
            case "PageUp": Scroll(6); return;
            case "PageDown": Scroll(-6); return;
            case "Tab":
                var suggest = model.Suggestions(catalog());
                if (suggest.Length > 0) model.Input = suggest[0] + " ";
                return;
        }
        bool upper = helper.Input.IsDown(SButton.LeftShift) || helper.Input.IsDown(SButton.RightShift);
        if (key.Length == 1 && key[0] is >= 'A' and <= 'Z') model.Append(upper ? key : key.ToLowerInvariant());
        else if (key.Length == 2 && key[0] == 'D' && char.IsAsciiDigit(key[1]))
            model.Append(upper ? ")!@#$%^&*("[key[1]-'0'].ToString() : key[1].ToString());
        else
        {
            string? ch = key switch { "Space" => " ", "OemMinus" => upper ? "_" : "-", "OemPlus" => upper ? "+" : "=",
                "OemPeriod" => upper ? ">" : ".", "OemComma" => upper ? "<" : ",", "OemQuestion" => upper ? "?" : "/",
                "OemQuotes" => upper ? "\"" : "'", "OemSemicolon" => upper ? ":" : ";",
                "OemOpenBrackets" => upper ? "{" : "[", "OemCloseBrackets" => upper ? "}" : "]",
                "OemPipe" => upper ? "|" : "\\", "OemTilde" => upper ? "~" : "`", _ => null };
            if (ch != null) model.Append(ch);
        }
    }

    private void Pad(string key)
    {
        if (key == "B") { Close(); return; }
        if (controls.Count == 0) return;
        if (key == "A") { controls[Math.Clamp(focus, 0, controls.Count-1)].Action(); return; }
        if (key == "LeftShoulder") { Scroll(6); return; }
        if (key == "RightShoulder") { Scroll(-6); return; }
        int dx = key == "DPadLeft" || key == "LeftThumbstickLeft" ? -1 : key == "DPadRight" || key == "LeftThumbstickRight" ? 1 : 0;
        int dy = key == "DPadUp" || key == "LeftThumbstickUp" ? -1 : key == "DPadDown" || key == "LeftThumbstickDown" ? 1 : 0;
        if (dx == 0 && dy == 0) return;
        var at = controls[Math.Clamp(focus, 0, controls.Count - 1)].Box;
        double best = double.MaxValue; int next = focus;
        for (int i = 0; i < controls.Count; i++)
        {
            var b = controls[i].Box;
            int x = b.X + b.W/2 - at.X - at.W/2, y = b.Y + b.H/2 - at.Y - at.H/2;
            int forward = x*dx+y*dy, sideways = Math.Abs(x*dy+y*dx);
            if (forward <= 0) continue;
            double score = forward + sideways * 3.0;
            if (score < best) { best = score; next = i; }
        }
        focus = next;
    }

    private void DrawButton(object batch, UiRect box, string label, bool selected)
    {
        gfx.Fill(batch, box, selected ? "focus" : "row");
        gfx.Fill(batch, new(box.X, box.Bottom - 2, box.W, 2), "border");
        gfx.Text(batch, label, box.X + 6, box.Y + Math.Max(0, (box.H - gfx.FontHeight)/2), box.W - 12);
    }

    private void Button(object batch, UiRect box, string label, Action action)
    {
        controls.Add(new(box, label, action));
        DrawButton(batch, box, label, focus == controls.Count-1);
    }

    private void Row(object batch, int x, int y, int width, int height, IReadOnlyList<(string Label, Action Run)> entries)
    {
        if (entries.Count == 0) return;
        for (int i = 0; i < entries.Count; i++)
        {
            int left = x + width*i/entries.Count, right = x + width*(i+1)/entries.Count;
            Button(batch, new(left, y, Math.Max(1, right-left-4), height), entries[i].Label, entries[i].Run);
        }
    }

    private void Draw(object batch)
    {
        controls.Clear();
        var v = gfx.View();
        int margin = v.H < 400 || v.W < 400 ? 6 : 12, x = margin, y = margin, w = v.W-2*margin, h = v.H-2*margin;
        gfx.Fill(batch, v, "backdrop");
        gfx.Fill(batch, new(x, y, w, h), "panel");
        int fh = gfx.FontHeight, row = Math.Max(mobile.Mobile ? 44 : 30, fh+6), gap = mobile.Mobile ? 6 : 4;
        if (h < 330) row = Math.Max(fh+4, Math.Min(row, (h-2*fh-28)/4));
        int left = x+8, width = w-16;
        if (width < 180 || h < row*4) { Close(); return; }
        gfx.Text(batch, "SMAPI Console", left, y+5, width-100, "accent");
        Button(batch, new(x+w-90, y+3, 80, row), "Close", Close);
        y += row+gap;
        if (h >= 380) { gfx.Text(batch, diagnostics(), left, y, width, "muted"); y += fh+gap; }
        Row(batch, left, y, width, row, [(width < 440 ? "Cmds" : "Commands", () => { showLog=false; scroll=0; }), ("Live log", () => { showLog=true; scroll=0; lastRead=0; }),
            ("Older", () => Scroll(5)), ("Newer", () => Scroll(-5)), ("Latest", () => { scroll=0; lastRead=0; })]); y += row+gap;

        var suggestion = model.Suggestions(catalog());
        int bottom = margin+h-8;
        bool showSuggestions = bottom-y >= 4*(row+gap)+2*fh;
        int reserve = (showSuggestions ? 3 : 2)*(row+gap);
        // Hide the keyboard on tiny viewports rather than render inaccessible
        // controls outside the panel; users can enlarge UI and reopen.
        bool keysFit = bottom-y-reserve >= row + 5*(20+gap);
        int keyHeight = !NativeEditorAvailable && keyboard && keysFit ? Math.Min(row, (bottom-y-reserve-row)/5-gap) : 0;
        int outputH = Math.Max(0, bottom-y-reserve-(keyHeight > 0 ? 5*(keyHeight+gap) : 0));
        if (outputH < fh+4) { Close(); return; }
        outputBox = new(left, y, width, outputH);
        gfx.Fill(batch, outputBox, "row");
        IReadOnlyList<string> lines = showLog ? log.Lines : model.Activity;
        int shown = Math.Max(0, (outputH-fh-4)/fh), end = Math.Max(0, lines.Count-scroll);
        int first = Math.Max(0, end-shown);
        gfx.Text(batch, showLog ? log.Status : "Command activity", left+5, y+2, width-10, "accent");
        for (int i = first; i < end; i++) gfx.Text(batch, lines[i], left+5, y+fh+2+(i-first)*fh, width-10);
        y += outputH+gap;
        var field = new UiRect(left, y, width, row);
        controls.Add(new(field, "Command", EditCommand));
        gfx.Fill(batch, field, "focus");
        string prompt = KeyboardBusy ? "Keyboard open..." : model.Input.Length == 0 ? "Tap to enter command" : "> " + model.Input;
        gfx.Text(batch, prompt, left+6, y+Math.Max(0,(row-fh)/2), width-12, "text", true); y += row+gap;
        Row(batch, left, y, width, row, [("Run", Submit), ("Prev", () => model.Recall(-1)), ("Next", () => model.Recall(1)),
            ("Clear", () => model.Input=""), (NativeEditorAvailable ? "Edit" : keyHeight > 0 ? "Hide keys" : "Keys", () => { if (NativeEditorAvailable) EditCommand(); else keyboard=!keyboard; focus=0; })]); y += row+gap;
        var picks = suggestion.Select(s => (s, (Action)(() => model.Input=s+" "))).ToList();
        if (picks.Count == 0) picks.Add(("help", () => model.Input="help"));
        if (showSuggestions) { Row(batch, left, y, width, row, picks); y += row+gap; }
        if (keyHeight > 0)
        {
            int kh = keyHeight;
            foreach (string alphabet in new[] { shift ? "!@#$%^&*()" : "1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm" })
            {
                var entries = alphabet.Select(c => (shift ? char.ToUpperInvariant(c).ToString() : c.ToString(),
                    (Action)(() => model.Append(shift ? char.ToUpperInvariant(c).ToString() : c.ToString())))).ToArray();
                Row(batch, left, y, width, kh, entries); y += kh+gap;
            }
            Row(batch, left, y, width, kh, [(shift ? "abc" : "ABC", () => shift=!shift), ("Space", () => model.Append(" ")),
                ("-", () => model.Append("-")), ("_", () => model.Append("_")), (".", () => model.Append(".")),
                ("=", () => model.Append("=")), ("\"", () => model.Append("\"")), ("/", () => model.Append("/")),
                (":", () => model.Append(":")), ("Back", model.Backspace)]);
        }
        focus = Math.Clamp(focus, 0, Math.Max(0, controls.Count-1));
        if (menu != null)
            try { gfx.DrawCursor(menu, batch); } catch { Report("native_cursor_draw_failed"); }
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        try { Close(); } catch { }
        mobile.Dispose();
        gfx.Dispose();
        helper.Events.Display.RenderedActiveMenu -= RenderButton;
        helper.Events.Input.ButtonPressed -= Input;
        helper.Events.Input.ButtonReleased -= InputReleased;
        helper.Events.GameLoop.UpdateTicked -= Tick;
        helper.Events.GameLoop.ReturnedToTitle -= Returned;
    }
}
