using System.Reflection;
using CinderboxConsoleBridge;
using Cinderbox.Game.Input;
using Cinderbox.Game.Mobile;
using Cinderbox.Game.Mobile.Hooks;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;
using StardewModdingAPI;
using StardewModdingAPI.Framework;
using StardewValley;
using StardewValley.Menus;

internal static class NativeMobileFixtures
{
    private static object? Field(object o, string name) => o.GetType().GetField(name, BindingFlags.Instance | BindingFlags.NonPublic)!.GetValue(o);
    internal static void Run(Action<bool,string> check)
    {
        var helper = new FixtureHelper();
        var statuses = new List<string>();
        Game1.options.uiScale = .9f;
        Game1.uiViewport = new(0,0,800,600);
        Context.IsWorldReady = false;
        var parent = new TitleMenu();
        Game1.activeClickableMenu = parent;
        using var console = new NativeConsoleRuntime(helper, typeof(SCore).Assembly, null, () => ["help"], () => "ready", statuses.Add, true);
        var batch = new SpriteBatch();
        helper.Events.Display.Render(batch);
        check(batch.LastDraw == "cursor" && batch.SpriteSource == new Rectangle(0,0,81,75), "normal art and cursor last");
        var hit = (UiRect)Field(console,"openButton")!;
        check(batch.SpriteDestination == new Rectangle(hit.X,hit.Y,hit.W,hit.H), "hitbox equals sprite destination");
        // Drag off: cancelled mouse press, no opening.
        helper.Events.Input.Press(SButton.MouseLeft);
        Game1.CursorX = 400; helper.Events.Input.Release(SButton.MouseLeft);
        check(!console.IsOpen, "release outside cancels");
        Game1.CursorX = 20;
        // A physical mouse must open the button even while DirectTouchEvents is bound.
        helper.Events.Input.Press(SButton.MouseLeft);
        helper.Events.Display.Render(batch);
        check(!console.IsOpen && batch.SpriteSource == new Rectangle(81,0,81,75) && batch.LastDraw == "cursor",
            "physical press draws pressed art before release");
        helper.Events.Input.Release(SButton.MouseLeft);
        check(console.IsOpen && helper.Input.Suppressed == SButton.MouseLeft, "physical mouse opens title console via UI coordinates");
        helper.Events.Input.Press(SButton.F8);
        helper.Events.Display.Render(batch);
        // Direct touch alone opens the same entry, without a synthetic mouse click.
        DirectTouchEvents.Down(20,20);
        helper.Events.Display.Render(batch);
        check(batch.SpriteSource == new Rectangle(81,0,81,75) && batch.LastDraw == "cursor", "direct touch pressed art");
        DirectTouchEvents.Up(20,20);
        var menu = TitleMenu.subMenu!;
        check(console.IsOpen && VirtualJoypad.Zones.Count == 1 && MobileInputHook.Handlers.Count == 1, "direct title opening and isolated input");
        check(VirtualJoypad.Zones.Values.Single().Width is >= 719 and <= 721 && !MobileInputHook.Handlers.Single()(), "scaled exclusion without blocking physical mouse");
        menu.draw(batch);
        check(batch.LastDraw == "cursor", "modal cursor drawn last");
        var model = (NativeConsoleModel)Field(console,"model")!;
        UiRect Box(string label)
        {
            foreach (var c in (System.Collections.IEnumerable)Field(console,"controls")!)
                if ((string)c.GetType().GetProperty("Label")!.GetValue(c)! == label)
                    return (UiRect)c.GetType().GetProperty("Box")!.GetValue(c)!;
            throw new Exception("No control: " + label);
        }
        void Tap(string label)
        {
            var box = Box(label);
            int x = box.X+box.W/2, y = box.Y+box.H/2;
            int rx = (int)(x*.9f), ry = (int)(y*.9f);
            menu.receiveLeftClick(x,y,true); // never deliver the same press twice
            DirectTouchEvents.Down(rx,ry); DirectTouchEvents.Up(rx,ry);
        }
        // Verify both physical delivery paths collapse into one command.
        var field = Box("Command");
        Game1.CursorX = field.X+field.W/2; Game1.CursorY = field.Y+field.H/2;
        model.Input = "help";
        helper.Events.Input.Press(SButton.MouseLeft);
        menu.receiveLeftClick(Game1.CursorX,Game1.CursorY,true);
        helper.Events.GameLoop.Tick(); helper.Events.GameLoop.Tick();
        check(KeyboardInput.Calls == 1 && KeyboardInput.Initial == "help", "physical mouse opens native command editor once");
        KeyboardInput.Pending!.SetResult("help");
        helper.Events.GameLoop.Tick();
        Tap("Command");
        check(KeyboardInput.Calls == 2 && KeyboardInput.Initial == "help", "native editor once, existing draft passed");
        KeyboardInput.Pending!.SetResult("help test");
        helper.Events.GameLoop.Tick();
        check(model.Input == "help test" && model.Activity.Count == 1, "keyboard completion edits only; no execution");
        Tap("Command");
        KeyboardInput.Pending!.SetResult("bad\ncommand"); helper.Events.GameLoop.Tick();
        check(model.Input == "help test", "reject multiline input");
        for (int i=0;i<40;i++) model.Add("line " + i);
        menu.draw(batch);
        var output = (UiRect)Field(console,"outputBox")!;
        int sx=(int)((output.X+20)*.9f), sy=(int)((output.Y+20)*.9f);
        DirectTouchEvents.Down(sx,sy); DirectTouchEvents.Move(sx,sy+72); DirectTouchEvents.Up(sx,sy+72);
        check((int)Field(console,"scroll")! > 0, "swipe scrolls older lines");
        Tap("Latest"); check((int)Field(console,"scroll")! == 0, "latest restores tail");
        model.Record("one"); model.Record("two"); model.Input = "draft";
        menu.draw(batch);
        Tap("Prev");
        var prev = Box("Prev");
        menu.receiveLeftClick(prev.X+prev.W/2,prev.Y+prev.H/2,true); // late compatibility forwarding
        helper.Events.GameLoop.Tick(); helper.Events.GameLoop.Tick();
        check(model.Input == "two", "forwarded touch clicks do not step history twice");
        // After the dedup window a real hardware mouse click still works.
        helper.Events.GameLoop.Tick();
        menu.receiveLeftClick(prev.X+prev.W/2,prev.Y+prev.H/2,true);
        helper.Events.GameLoop.Tick(); helper.Events.GameLoop.Tick();
        check(model.Input == "one", "physical mouse remains usable inside console");
        model.Input = "help test";
        Tap("Command");
        var late = KeyboardInput.Pending!;
        helper.Events.Input.Press(SButton.F8);
        check(!console.IsOpen && VirtualJoypad.Zones.Count == 0 && MobileInputHook.Handlers.Count == 0, "close releases zone and pre handler");
        helper.Events.Input.Press(SButton.F8);
        late.SetResult("stale"); helper.Events.GameLoop.Tick();
        check(model.Input == "help test", "late result cannot edit reopened menu");
        menu = TitleMenu.subMenu!;
        Game1.uiViewport = new(0,0,600,340);
        menu.gameWindowSizeChanged(new(0,0,800,600),Game1.uiViewport);
        menu.draw(batch);
        check(console.IsOpen && Box("Command").Bottom <= 340 && VirtualJoypad.Zones.Values.Single().Width is >= 539 and <= 541, "compact viewport and exclusion resize");
        Tap("Command");
        KeyboardInput.Pending!.SetException(new InvalidOperationException("keyboard unavailable"));
        helper.Events.GameLoop.Tick(); menu.draw(batch);
        check(Box("Command").W > 0 && statuses.Contains("native_keyboard_unavailable"), "keyboard failure degrades locally");
        helper.Events.Input.Press(SButton.F8);
        Context.IsWorldReady = true;
        var pause = new GameMenu();
        Game1.activeClickableMenu = pause;
        Game1.uiViewport = new(0,0,1024,700);
        Game1.CursorX = 20; Game1.CursorY = 20;
        helper.Events.Display.Render(batch);
        check(batch.LastDraw == "cursor", "pause entry cursor drawn last");
        helper.Events.Input.Press(SButton.MouseLeft);
        helper.Events.GameLoop.Tick(); // missing release callback fallback
        check(console.IsOpen, "physical mouse opens pause console without release event");
        console.Dispose();
        check(DirectTouchEvents.Subscribers == 0 && VirtualJoypad.Zones.Count == 0 && MobileInputHook.Handlers.Count == 0, "dispose removes callbacks");
        Game1.CursorX = Game1.CursorY = 20; Game1.options.uiScale = 1; Game1.uiViewport = new(0,0,800,600); Game1.activeClickableMenu = null;

        var history = new NativeConsoleModel();
        history.Record("help"); history.Input = "draft";
        history.Recall(-1); check(history.Input == "help", "history previous");
        history.Recall(1); check(history.Input == "draft", "history restores unfinished draft");
        history.Input = "a😀"; history.Backspace(); check(history.Input == "a", "unicode deletion");
        Console.WriteLine("CB_SC14_MOBILE_CONSOLE_FIXTURES_PASS");
    }
}
namespace Cinderbox.Game.Input
{
    public static class DirectTouchEvents
    {
        public static event Action<int,int>? Began;
        public static event Action<int,int,int>? Held, Ended;
        public static void Down(int x,int y) => Began?.Invoke(x,y);
        public static void Move(int x,int y) => Held?.Invoke(x,y,0);
        public static void Up(int x,int y) => Ended?.Invoke(x,y,0);
        public static int Subscribers => (Began?.GetInvocationList().Length ?? 0) + (Held?.GetInvocationList().Length ?? 0) + (Ended?.GetInvocationList().Length ?? 0);
    }
}
namespace Cinderbox.Game.Mobile
{
    public static class VirtualJoypad
    {
        public static Dictionary<string,Rectangle> Zones = [];
        public static void SetUIExclusionZone(string key, Rectangle box, bool block) { if (block) Zones[key] = box; }
        public static void RemoveUIExclusionZone(string key) => Zones.Remove(key);
    }
}
namespace Cinderbox.Game.Mobile.Hooks
{
    public static class MobileInputHook
    {
        public static List<Func<bool>> Handlers = [];
        public static void AddSimplePreInputHandler(Func<bool> handler) => Handlers.Add(handler);
        public static void RemoveSimplePreInputHandler(Func<bool> handler) => Handlers.Remove(handler);
    }
}
namespace Microsoft.Xna.Framework.Input
{
    public static class KeyboardInput
    {
        public static int Calls;
        public static string? Initial;
        public static TaskCompletionSource<string>? Pending;
        public static Task<string> Show(string title,string description,string initial,bool password)
        {
            Calls++; Initial = initial; Pending = new(); return Pending.Task;
        }
    }
}
