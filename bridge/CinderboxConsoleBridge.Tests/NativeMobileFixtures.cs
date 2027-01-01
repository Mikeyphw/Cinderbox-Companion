using CinderboxConsoleBridge;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;
using StardewModdingAPI;
using StardewModdingAPI.Framework;
using StardewValley;
using StardewValley.Menus;
using Cinderbox.Game.Input;
using Cinderbox.Game.Mobile;

internal static class NativeMobileFixtures
{
    internal static void Run(Action<bool,string> check)
    {
        var diagnostics = new List<string>();
        using (var mobile = new NativeMobileInput(typeof(Rectangle), diagnostics.Add))
        {
            check(mobile.KeyboardAvailable && mobile.DirectAvailable, "exact optional mobile runtime ABI");
            mobile.UpdateZone(new(10,20,100,200), .9f);
            check(VirtualJoypad.Zone == new Rectangle(10,20,100,200) && VirtualJoypad.Ui, "UI exclusion zone contract");
            int calls = VirtualJoypad.Sets;
            mobile.UpdateZone(new(10,20,100,200), .9f);
            check(VirtualJoypad.Sets == calls, "unchanged exclusion not republished");
            DirectTouchEvents.Press(1,1); DirectTouchEvents.Release(1,1);
            check(mobile.Drain().Length == 0, "outside touches ignored");
            DirectTouchEvents.Press(45,90); DirectTouchEvents.Move(54,99); DirectTouchEvents.Move(63,108); DirectTouchEvents.Release(63,108);
            var touches = mobile.Drain();
            check(touches.Length == 3 && touches[0] == new NativeMobileInput.Touch(NativeMobileInput.Phase.Began,50,100)
                && touches[2].Phase == NativeMobileInput.Phase.Ended, "scaled touch and coalesced moves");
            check(mobile.MouseDuplicate(50,100), "duplicate synthetic click");
            DirectTouchEvents.Press(45,90); DirectTouchEvents.Press(54,99); DirectTouchEvents.Release(54,99);
            check(mobile.Drain().Length == 0, "ambiguous multiple touches canceled");
            var owner = new object();
            check(mobile.ShowKeyboard(owner, "draft") && KeyboardInput.Initial == "draft", "native keyboard seeded");
            check(!mobile.ShowKeyboard(owner, "other"), "single dialog");
            KeyboardInput.Complete("help");
            check(mobile.PollKeyboard(owner, out var value) && value == "help", "keyboard result on owner thread");
            check(mobile.ShowKeyboard(owner, "draft"), "second dialog");
            KeyboardInput.Complete(null);
            check(mobile.PollKeyboard(owner, out value) && value == null, "cancel leaves draft");
            check(mobile.ShowKeyboard(owner, "draft"), "third dialog");
            mobile.InvalidateKeyboard(); KeyboardInput.Complete("stale");
            check(mobile.PollKeyboard(new object(), out value) && value == null, "obsolete dialog ignored");
            check(mobile.ShowKeyboard(owner, "draft"), "faulting dialog");
            KeyboardInput.Fail();
            check(mobile.PollKeyboard(owner, out value) && value == null && !mobile.KeyboardAvailable, "fault disables native keyboard only");
            mobile.ClearZone(); check(VirtualJoypad.Zone == null, "remove only owned zone");
        }
        check(DirectTouchEvents.SubscriberCount == 0 && VirtualJoypad.Zone == null, "detach on dispose");
        using (var mobile = new NativeMobileInput(typeof(Rectangle), diagnostics.Add))
        {
            VirtualJoypad.FailSet = true;
            mobile.UpdateZone(new(0,0,800,600),1);
            check(!mobile.DirectAvailable && mobile.KeyboardAvailable && VirtualJoypad.Zone == null, "failed zone rolls back and falls back");
            VirtualJoypad.FailSet = false;
        }
        var model = new NativeConsoleModel();
        check(model.ReplaceDraft("debug warp Farm 1 2") && !model.ReplaceDraft("a\nb") && !model.ReplaceDraft(new string('a',1025)), "native text validation");
        model.Record("help"); model.Input = "draft"; model.Recall(-1); model.Recall(1);
        check(model.Input == "draft", "history restores unfinished command");

        var helper = new FixtureHelper(); var queue = new Queue<string>(); var reports = new List<string>();
        using var execution = new CommandExecution(typeof(SCore).Assembly, new CommandManager(), queue.Enqueue, (_,_,_) => {}, reports.Add);
        using var console = new NativeConsoleRuntime(helper, typeof(SCore).Assembly, execution, () => ["help"], () => "ready", reports.Add);
        Game1.uiViewport = new(0,0,800,600); Game1.options.uiScale = .9f;
        var title = new TitleMenu(); Game1.activeClickableMenu = title; Context.IsWorldReady = false;
        helper.Events.Display.Render(new());
        DirectTouchEvents.Press(23,23); DirectTouchEvents.Release(23,23);
        helper.Events.GameLoop.Tick();
        check(console.IsOpen && VirtualJoypad.Zone == new Rectangle(0,0,800,600), "direct title launcher and modal exclusion");
        var menu = TitleMenu.subMenu!; var batch = new SpriteBatch(); menu.draw(batch);
        // Find the actual rendered command row (not a private implementation field).
        var command = batch.TextPositions.Single(t => t.Text == "Tap to enter SMAPI command");
        int x = (int)((command.Position.X+20)*.9f), y = (int)((command.Position.Y+5)*.9f);
        DirectTouchEvents.Press(x,y); menu.receiveLeftClick((int)(x/.9f),(int)(y/.9f),true); DirectTouchEvents.Release(x,y);
        helper.Events.GameLoop.Tick();
        check(KeyboardInput.Initial == "" && KeyboardInput.Pending, "tap opens native keyboard once");
        KeyboardInput.Complete("help"); helper.Events.GameLoop.Tick();
        batch = new(); menu.draw(batch);
        var run = batch.TextPositions.Single(t => t.Text == "Run");
        x = (int)((run.Position.X+10)*.9f); y = (int)((run.Position.Y+4)*.9f);
        DirectTouchEvents.Press(x,y); DirectTouchEvents.Move(x,y-80); DirectTouchEvents.Release(x,y-80);
        helper.Events.GameLoop.Tick(); check(queue.Count == 0, "drag off Run must not submit");
        DirectTouchEvents.Press(x,y); menu.receiveLeftClick((int)(x/.9f),(int)(y/.9f),true); DirectTouchEvents.Release(x,y);
        helper.Events.GameLoop.Tick();
        check(queue.Count == 1, "direct tap plus synthetic click submits exactly once");
        menu.receiveKeyPress(Keys.Escape);
        check(!console.IsOpen && VirtualJoypad.Zone == null && TitleMenu.subMenu == null, "close releases modal exclusion");
        Context.IsWorldReady = true; Game1.activeClickableMenu = new GameMenu();
        helper.Events.Input.Press(SButton.RightStick);
        check(console.IsOpen, "mobile pause console");
        var resized = Game1.activeClickableMenu!;
        Game1.uiViewport = new(0,0,1024,700);
        resized.gameWindowSizeChanged(new(0,0,800,600),Game1.uiViewport);
        check(VirtualJoypad.Zone == new Rectangle(0,0,1024,700), "mobile resize updates exclusion");
        var foreign = new GameMenu(); Game1.activeClickableMenu = foreign;
        helper.Events.GameLoop.Tick();
        check(!console.IsOpen && ReferenceEquals(Game1.activeClickableMenu,foreign) && VirtualJoypad.Zone == null, "foreign menu retained and zone released");
        Game1.options.uiScale = 1; Game1.activeClickableMenu = null;
        check(reports.Count == 0, "no native runtime errors: " + string.Join(",",reports));
        Console.WriteLine("CB_SC10_HF01_SC13_MOBILE_FIXTURES_PASS");
    }
}

namespace Cinderbox.Game.Input
{
    public static class DirectTouchEvents
    {
        public static event Action<int,int>? Began;
        public static event Action<int,int,int>? Held, Ended;
        public static int SubscriberCount => (Began?.GetInvocationList().Length ?? 0) + (Held?.GetInvocationList().Length ?? 0) + (Ended?.GetInvocationList().Length ?? 0);
        public static void Press(int x,int y) => Began?.Invoke(x,y);
        public static void Move(int x,int y) => Held?.Invoke(x,y,0);
        public static void Release(int x,int y) => Ended?.Invoke(x,y,0);
    }
}
namespace Cinderbox.Game.Mobile
{
    public static class VirtualJoypad
    {
        public static Rectangle? Zone;
        public static bool Ui, FailSet;
        public static int Sets;
        public static void SetUIExclusionZone(string id, Rectangle rect, bool ui) { Zone=rect; Ui=ui; Sets++; if (FailSet) throw new InvalidOperationException(); }
        public static void RemoveUIExclusionZone(string id) => Zone = null;
    }
}
namespace Microsoft.Xna.Framework.Input
{
    public static class KeyboardInput
    {
        private static TaskCompletionSource<string>? source;
        public static string? Initial;
        public static bool Pending => source?.Task.IsCompleted == false;
        public static Task<string> Show(string title,string description,string defaultText,bool password)
        { Initial=defaultText; source = new(); return source.Task; }
        public static void Complete(string? text) => source!.SetResult(text!);
        public static void Fail() => source!.SetException(new InvalidOperationException());
    }
}
