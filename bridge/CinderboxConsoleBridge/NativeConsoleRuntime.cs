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
    private readonly Type nativeType, titleType, gameMenuType;
    private readonly MemberInfo activeMenu, subMenu;
    private readonly PropertyInfo batchProperty;
    private readonly string? logPath;
    private readonly NativeConsoleModel model = new();
    private readonly List<Control> controls = [];
    private sealed record Control(UiRect Box, string Label, Action Action);
    private object? menu, parent, buttonOwner;
    private bool titleSession, showLog, keyboard, shift, disposed;
    private UiRect outputBox;
    private object? touchOwner;
    private Control? touchControl;
    private UiRect touchLauncher;
    private int touchX, touchY, scrollY;
    private bool dragging, scrollTouch, fallbackScroll;
    private (object Owner, int X, int Y, bool Launcher, long Time)? pendingMouse;
    internal string MobileStatus => $"mobile_keyboard={(mobile.KeyboardAvailable ? "native" : "fallback")} mobile_touch={(mobile.DirectAvailable ? "direct" : "menu")}";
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
        Func<IEnumerable<string>> catalog, Func<string> diagnostics, Action<string> status, bool enableMobile = true)
    {
        this.helper = helper; this.execution = execution; this.catalog = catalog; this.diagnostics = diagnostics; this.status = status;
        var gameAssembly = smapi.GetType("StardewModdingAPI.Framework.SChatBox", true)!.BaseType!.Assembly;
        var game = gameAssembly.GetType("StardewValley.Game1", true)!;
        var menuType = gameAssembly.GetType("StardewValley.Menus.IClickableMenu", true)!;
        titleType = gameAssembly.GetType("StardewValley.Menus.TitleMenu", true)!;
        gameMenuType = gameAssembly.GetType("StardewValley.Menus.GameMenu", true)!;
        batchProperty = typeof(RenderedActiveMenuEventArgs).GetProperty("SpriteBatch") ?? throw new MissingMemberException("SpriteBatch");
        gfx = new(game, batchProperty.PropertyType);
        activeMenu = gfx.Member(game, "activeClickableMenu");
        subMenu = gfx.Member(titleType, "subMenu");
        nativeType = NativeMenuFactory.Build(menuType, gfx.SpriteBatch, gfx.Keys, gfx.Buttons, gfx.Rectangle);
        logPath = NativeConsoleLog.Resolve(smapi);
        mobile = new(gfx.Rectangle, Report, enableMobile);
        keyboard = false;
        model.Add("Local SMAPI console. Type help to discover commands.");
        helper.Events.Display.RenderedActiveMenu += RenderButton;
        try
        {
            helper.Events.Input.ButtonPressed += Input;
            helper.Events.GameLoop.UpdateTicked += Tick;
            helper.Events.GameLoop.ReturnedToTitle += Returned;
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
        if (disposed || menu != null || Context.ScreenId != 0) return;
        openButton = default; buttonOwner = null;
        try
        {
            var owner = Active;
            if (owner == null || !CanOpen(owner)) return;
            var view = gfx.View();
            int width = Math.Max(160, gfx.Width("SMAPI Console") + 40), height = Math.Max(52, gfx.FontHeight + 22);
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
            var batch = batchProperty.GetValue(e)!;
            DrawButton(batch, box, "SMAPI Console", false);
            openButton = box; buttonOwner = owner;
            mobile.UpdateZone(box, gfx.UiScale());
        }
        catch { openButton = default; buttonOwner = null; Report("native_button_draw_failed"); }
        finally { if (buttonOwner == null && menu == null && Context.ScreenId == 0) mobile.ClearZone(); }
    }

    private void Input(object? sender, ButtonPressedEventArgs e)
    {
        if (disposed || Context.ScreenId != 0) return;
        try
        {
            if (menu != null)
            {
                if (OwnsMenu() && e.Button == SButton.F8) { helper.Input.Suppress(e.Button); Close(); }
                if (OwnsMenu() && e.Button == SButton.MouseLeft && mobile.ZoneActive)
                {
                    var (x, y) = gfx.Cursor();
                    if (mobile.MouseDuplicate(x,y)) helper.Input.Suppress(e.Button);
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
                if (shortcut && (mobile.ZoneActive || mobile.MouseDuplicate(x,y)))
                {
                    if (!mobile.MouseDuplicate(x,y) && owner != null) pendingMouse = (owner, x, y, true, Environment.TickCount64);
                    helper.Input.Suppress(e.Button); return;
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
        parent = owner; scroll = focus = 0; controls.Clear(); lastRead = 0; ResetTouch(); pendingMouse = null;
        var v = gfx.View();
        var created = Activator.CreateInstance(nativeType, new object[] { new Action<string, object?[]>(Dispatch), v.X, v.Y, v.W, v.H })!;
        try
        {
            if (titleSession) NativeConsoleGraphics.Set(subMenu, null, created);
            else NativeConsoleGraphics.Set(activeMenu, null, created);
            menu = created;
            mobile.UpdateZone(v, gfx.UiScale());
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
            ResetTouch(); pendingMouse = null; mobile.InvalidateKeyboard(); mobile.ClearZone();
        }
    }

    private void Returned(object? sender, ReturnedToTitleEventArgs e)
    {
        Close(); mobile.ClearZone(); pendingMouse = null; ResetTouch(); openButton = default; buttonOwner = null;
    }

    private void Tick(object? sender, UpdateTickedEventArgs e)
    {
        if (disposed || Context.ScreenId != 0) return;
        try
        {
            if (menu != null && !OwnsMenu()) Close();
            if (mobile.KeyboardPending) { mobile.Drain(); ResetTouch(); pendingMouse = null; }
            if (mobile.PollKeyboard(menu, out var entered))
            {
                if (entered != null && OwnsMenu())
                {
                    if (!model.ReplaceDraft(entered)) { model.Add("Command text must be at most 1024 characters and single-line."); showLog = false; }
                }
                if (!mobile.KeyboardAvailable) keyboard = true;
            }
            if (menu == null)
            {
                if (buttonOwner == null || !ReferenceEquals(Active, buttonOwner) || !CanOpen(buttonOwner))
                { mobile.ClearZone(); ResetTouch(); pendingMouse = null; return; }
            }
            else mobile.UpdateZone(gfx.View(), gfx.UiScale());
            if (!mobile.KeyboardPending)
            {
                foreach (var touch in mobile.Drain()) { if (mobile.KeyboardPending) break; HandleTouch(touch); }
                if (!mobile.KeyboardPending && pendingMouse is { } mouse && Environment.TickCount64 - mouse.Time >= 40)
                {
                    pendingMouse = null;
                    if (!mobile.MouseDuplicate(mouse.X, mouse.Y))
                    {
                        if (mouse.Launcher && menu == null && ReferenceEquals(Active, mouse.Owner) && openButton.Contains(mouse.X,mouse.Y)) Open(mouse.Owner);
                        else if (!mouse.Launcher && ReferenceEquals(menu, mouse.Owner) && OwnsMenu()) Activate(mouse.X, mouse.Y);
                    }
                }
            }
            else { mobile.Drain(); ResetTouch(); pendingMouse = null; }
            if (menu == null || !OwnsMenu()) return;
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
                    int x = (int)args[0]!, y = (int)args[1]!;
                    if (mobile.KeyboardPending || mobile.MouseDuplicate(x,y)) break;
                    if (mobile.ZoneActive) pendingMouse = (menu!, x, y, false, Environment.TickCount64);
                    else if (outputBox.Contains(x,y)) { fallbackScroll = true; scrollY = y; }
                    else Activate(x,y);
                    break;
                case "leftClickHeld":
                    if (fallbackScroll && !mobile.ZoneActive && !mobile.KeyboardPending) DragScroll((int)args[1]!);
                    break;
                case "releaseLeftClick":
                    if (fallbackScroll && !mobile.ZoneActive && !mobile.KeyboardPending) DragScroll((int)args[1]!);
                    fallbackScroll = false; break;
                case "receiveScrollWheelAction": if (!mobile.KeyboardPending) Scroll(Math.Sign((int)args[0]!) * 3); break;
                case "receiveKeyPress": if (!mobile.KeyboardPending || args[0]!.ToString() == "Escape") Key(args[0]!.ToString()!); break;
                case "receiveGamePadButton": if (!mobile.KeyboardPending || args[0]!.ToString() == "B") Pad(args[0]!.ToString()!); break;
                case "gameWindowSizeChanged":
                    var v = gfx.View();
                    NativeConsoleGraphics.Set(gfx.Member(menu!.GetType(), "xPositionOnScreen"), menu, v.X);
                    NativeConsoleGraphics.Set(gfx.Member(menu.GetType(), "yPositionOnScreen"), menu, v.Y);
                    NativeConsoleGraphics.Set(gfx.Member(menu.GetType(), "width"), menu, v.W);
                    NativeConsoleGraphics.Set(gfx.Member(menu.GetType(), "height"), menu, v.H);
                    controls.Clear(); focus = 0; outputBox = default; ResetTouch(); pendingMouse = null; mobile.UpdateZone(v, gfx.UiScale()); break;
            }
        }
        catch { Report("native_console_ui_failed"); Close(); }
    }

    private void ResetTouch()
    {
        touchOwner = null; touchControl = null; touchLauncher = default; dragging = scrollTouch = fallbackScroll = false;
    }

    private void Activate(int x, int y)
    {
        for (int i = 0; i < controls.Count; i++)
            if (controls[i].Box.Contains(x,y)) { focus = i; controls[i].Action(); break; }
    }

    // A finger owns one control until release. A swipe never fires a button,
    // and a stale layout/menu cannot consume a release from an earlier session.
    private void HandleTouch(NativeMobileInput.Touch touch)
    {
        int x = touch.X, y = touch.Y;
        if (touch.Phase == NativeMobileInput.Phase.Began)
        {
            ResetTouch(); touchX = x; touchY = scrollY = y;
            if (menu == null)
            {
                if (buttonOwner != null && ReferenceEquals(Active,buttonOwner) && openButton.Contains(x,y))
                { touchOwner = buttonOwner; touchLauncher = openButton; }
            }
            else if (OwnsMenu())
            {
                touchOwner = menu; touchControl = controls.FirstOrDefault(c => c.Box.Contains(x,y));
                scrollTouch = outputBox.Contains(x,y);
            }
            return;
        }
        if (touchOwner == null) return;
        if (Math.Abs((long)x-touchX) > 14 || Math.Abs((long)y-touchY) > 14) dragging = true;
        if (scrollTouch && dragging && ReferenceEquals(touchOwner,menu) && OwnsMenu())
        {
            DragScroll(y);
        }
        if (touch.Phase != NativeMobileInput.Phase.Ended) return;
        var owner = touchOwner; var control = touchControl; var launcher = touchLauncher; bool tap = !dragging;
        ResetTouch();
        if (!tap) return;
        if (menu == null && ReferenceEquals(Active,owner) && ReferenceEquals(buttonOwner,owner) && openButton == launcher && launcher.Contains(x,y)) Open(owner);
        else if (ReferenceEquals(menu,owner) && OwnsMenu() && control != null && control.Box.Contains(x,y))
        {
            int index = controls.FindIndex(c => c.Box == control.Box && c.Label == control.Label);
            if (index >= 0) { focus = index; controls[index].Action(); }
        }
    }

    private void DragScroll(int y)
    {
        int line = Math.Max(22, gfx.FontHeight);
        int delta = (y-scrollY)/line;
        if (delta != 0) { Scroll(delta); scrollY += delta*line; }
    }

    private void EditCommand()
    {
        if (menu == null || mobile.KeyboardPending) return;
        if (mobile.KeyboardAvailable && mobile.ShowKeyboard(menu, model.Input)) { keyboard = false; return; }
        keyboard = true;
    }

    private void Submit()
    {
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
        controls.Clear(); outputBox = default;
        var v = gfx.View();
        int margin = 12, x = margin, y = margin, w = v.W-2*margin, h = v.H-2*margin;
        gfx.Fill(batch, v, "backdrop");
        gfx.Fill(batch, new(x, y, w, h), "panel");
        int fh = gfx.FontHeight, row = Math.Max(v.H >= 520 ? 52 : 40, fh+12), gap = 6;
        int left = x+10, width = w-20;
        if (width < 180 || h < row*4) { if (!mobile.KeyboardPending) Close(); return; }
        gfx.Text(batch, "SMAPI Console", left, y+5, width-124, "accent");
        Button(batch, new(x+w-110, y+3, 100, row), "Close", Close);
        y += row+gap;
        gfx.Text(batch, diagnostics(), left, y, width, "muted"); y += fh+gap;
        var navigation = new List<(string Label, Action Run)> { ("Commands", () => { showLog=false; scroll=0; }), ("Live log", () => { showLog=true; scroll=0; lastRead=0; }) };
        if (width >= 480) { navigation.Add(("Older", () => Scroll(5))); navigation.Add(("Newer", () => Scroll(-5))); }
        navigation.Add(("Latest", () => { scroll=0; lastRead=0; }));
        Row(batch, left, y, width, row, navigation); y += row+gap;

        var suggestion = model.Suggestions(catalog());
        int bottom = margin+h-8;
        bool narrow = width < 480;
        int reserve = (narrow ? 4 : 3)*(row+gap);
        // Hide the keyboard on tiny viewports rather than render inaccessible
        // controls outside the panel; users can enlarge UI and reopen.
        bool keysFit = width >= 320 && bottom-y-reserve >= fh+4 + 5*(24+gap);
        int keyHeight = keyboard && keysFit ? Math.Min(row, (bottom-y-reserve-fh-4)/5-gap) : 0;
        int outputH = Math.Max(0, bottom-y-reserve-(keyHeight > 0 ? 5*(keyHeight+gap) : 0));
        if (outputH < fh+4) { if (!mobile.KeyboardPending) Close(); return; }
        outputBox = new(left, y, width, outputH);
        gfx.Fill(batch, outputBox, "row");
        IReadOnlyList<string> lines = showLog ? log.Lines : model.Activity;
        int shown = Math.Max(0, (outputH-fh-4)/fh), end = Math.Max(0, lines.Count-scroll);
        int first = Math.Max(0, end-shown);
        gfx.Text(batch, showLog ? log.Status : "Command activity", left+5, y+2, width-10, "accent");
        for (int i = first; i < end; i++) gfx.Text(batch, lines[i], left+5, y+fh+2+(i-first)*fh, width-10);
        y += outputH+gap;
        var commandBox = new UiRect(left, y, width, row);
        controls.Add(new(commandBox, "Edit command", EditCommand));
        gfx.Fill(batch, commandBox, "focus");
        gfx.Text(batch, mobile.KeyboardPending ? "Keyboard open..." : model.Input.Length == 0 ? "Tap to enter SMAPI command" : "> "+model.Input,
            left+10, y+Math.Max(0,(row-fh)/2), width-20, "text", true); y += row+gap;
        var actions = new List<(string Label, Action Run)> { ("Run", Submit), ("Prev", () => model.Recall(-1)), ("Next", () => model.Recall(1)),
            ("Clear", () => model.Input=""), (keyHeight > 0 ? "Hide keys" : "Keys",
                () => { keyboard=!keyboard; focus=0; }) };
        Row(batch, left, y, width, row, narrow ? actions.Take(3).ToArray() : actions); y += row+gap;
        if (narrow) { Row(batch, left, y, width, row, actions.Skip(3).ToArray()); y += row+gap; }
        var picks = suggestion.Take(Math.Max(1,width/112)).Select(s => (s, (Action)(() => model.Input=s+" "))).ToList();
        if (picks.Count == 0) picks.Add(("help", () => model.Input="help"));
        Row(batch, left, y, width, row, picks); y += row+gap;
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
        // The game owns its mouse cursor. Re-draw it after the modal if exposed.
        if (menu != null)
        {
            var drawMouse = menu.GetType().GetMethods(NativeConsoleGraphics.All).FirstOrDefault(m => m.Name == "drawMouse"
                && m.GetParameters().Length > 0 && m.GetParameters()[0].ParameterType == gfx.SpriteBatch
                && m.GetParameters().Skip(1).All(p => p.IsOptional));
            if (drawMouse != null) drawMouse.Invoke(menu, new[] { batch }.Concat(drawMouse.GetParameters().Skip(1).Select(_ => Type.Missing)).ToArray());
        }
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        try { Close(); } catch { }
        mobile.Dispose();
        helper.Events.Display.RenderedActiveMenu -= RenderButton;
        helper.Events.Input.ButtonPressed -= Input;
        helper.Events.GameLoop.UpdateTicked -= Tick;
        helper.Events.GameLoop.ReturnedToTitle -= Returned;
    }
}
