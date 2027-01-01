using CinderboxConsoleBridge;
using StardewModdingAPI;
using StardewModdingAPI.Events;
using StardewModdingAPI.Framework;
using StardewValley;
using StardewValley.Menus;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;

internal static class NativeConsoleLifecycleFixtures
{
    internal static void Run(Action<bool,string> check)
    {
        var helper = new FixtureHelper();
        var statuses = new List<string>();
        var queue = new Queue<string>();
        var outcomes = new List<string>();
        var manager = new CommandManager();
        using var execution = new CommandExecution(typeof(SCore).Assembly, manager, queue.Enqueue,
            (_,_,result) => outcomes.Add(result), statuses.Add);
        using var console = new NativeConsoleRuntime(helper, typeof(SCore).Assembly, execution,
            () => ["help"], () => "ready", statuses.Add, false);
        check(console.Ready, "console runtime bound");

        var title = new TitleMenu();
        Game1.activeClickableMenu = title;
        Context.IsWorldReady = false;
        helper.Events.Display.Render(new());
        helper.Events.Input.Press(SButton.MouseLeft);
        helper.Events.Input.Release(SButton.MouseLeft);
        check(console.IsOpen && TitleMenu.subMenu != null && ReferenceEquals(Game1.activeClickableMenu, title)
            && helper.Input.Suppressed == SButton.MouseLeft, "open title through UI hitbox");
        var menu = TitleMenu.subMenu!;
        var batch = new SpriteBatch();
        menu.draw(batch);
        check(batch.Calls > 10 && console.IsOpen, "draw actual menu controller");
        foreach (var key in new[] { Keys.H, Keys.E, Keys.L, Keys.P, Keys.Enter }) menu.receiveKeyPress(key);
        check(queue.Count == 1, "title command queued");
        check(manager.TryParse(queue.Dequeue(), out var name, out var args, out var cmd, out _), "title command parsed");
        cmd!.Callback(name!, args!);
        check(outcomes.Last() == "callback_returned", "title command returned through native callback");
        menu.receiveKeyPress(Keys.Escape);
        check(!console.IsOpen && TitleMenu.subMenu == null && ReferenceEquals(Game1.activeClickableMenu, title), "restore title after close");

        Context.IsWorldReady = true;
        var pause = new GameMenu();
        Game1.activeClickableMenu = pause;
        helper.Events.Input.Press(SButton.RightStick);
        check(console.IsOpen && !ReferenceEquals(Game1.activeClickableMenu, pause), "open from pause via gamepad");
        var pauseConsole = Game1.activeClickableMenu!;
        Game1.uiViewport = new(0,0,1024,700);
        pauseConsole.gameWindowSizeChanged(new(0,0,800,600), Game1.uiViewport);
        check(pauseConsole.width == 1024 && pauseConsole.height == 700, "resize native bounds");
        pauseConsole.receiveGamePadButton(Buttons.B);
        check(!console.IsOpen && ReferenceEquals(Game1.activeClickableMenu, pause), "restore pause menu");

        Game1.activeClickableMenu = null;
        helper.Events.Input.Press(SButton.F8);
        check(console.IsOpen, "open from world keyboard");
        Game1.activeClickableMenu = new GameMenu();
        var foreign = Game1.activeClickableMenu;
        helper.Events.GameLoop.Tick();
        check(!console.IsOpen && ReferenceEquals(Game1.activeClickableMenu, foreign), "never overwrite foreign menu");
        Context.ScreenId = 1;
        helper.Events.Input.Press(SButton.F8);
        check(!console.IsOpen, "no secondary screen menu");
        Context.ScreenId = 0;
        Game1.activeClickableMenu = null;
        check(statuses.Count == 0, "no lifecycle capability failures: " + string.Join(",", statuses));
    }
}

namespace StardewValley.Menus
{
    public class IClickableMenu : FixtureMenu
    {
        public IClickableMenu(int x,int y,int width,int height,bool close=false) : base(x,y,width,height,close) { }
    }
    public class TitleMenu : IClickableMenu
    {
        public static IClickableMenu? subMenu;
        public bool isTransitioningButtons;
        public bool titleInPosition = true;
        public int buttonsToShow = 4;
        public List<FixtureButton> buttons = [new(new(100,400,100,40))];
        public TitleMenu() : base(0,0,800,600) { }
    }
    public class FixtureButton(Rectangle value) { public Rectangle bounds = value; }
    public class GameMenu : IClickableMenu { public GameMenu() : base(100,100,600,400) { } }
}
namespace StardewModdingAPI
{
    public enum SButton { MouseLeft, F8, RightStick, LeftShift, RightShift }
    public interface IModHelper { FixtureEvents Events { get; } FixtureInput Input { get; } }
    public sealed class FixtureHelper : IModHelper { public FixtureEvents Events { get; } = new(); public FixtureInput Input { get; } = new(); }
    public sealed class FixtureInput
    {
        public SButton? Suppressed;
        public void Suppress(SButton b) => Suppressed = b;
        public bool IsDown(SButton b) => false;
    }
    public sealed class FixtureEvents { public FixtureDisplay Display { get; } = new(); public FixtureInputEvents Input { get; } = new(); public FixtureLoop GameLoop { get; } = new(); }
    public sealed class FixtureDisplay
    {
        public event EventHandler<RenderedActiveMenuEventArgs>? RenderedActiveMenu;
        public void Render(SpriteBatch b) => RenderedActiveMenu?.Invoke(this, new(b));
    }
    public sealed class FixtureInputEvents
    {
        public event EventHandler<ButtonPressedEventArgs>? ButtonPressed;
        public event EventHandler<ButtonReleasedEventArgs>? ButtonReleased;
        public void Release(SButton b) => ButtonReleased?.Invoke(this, new(b));
        public void Press(SButton b) => ButtonPressed?.Invoke(this, new(b));
    }
    public sealed class FixtureLoop
    {
        public event EventHandler<UpdateTickedEventArgs>? UpdateTicked;
        public event EventHandler<ReturnedToTitleEventArgs>? ReturnedToTitle;
        public void Tick() => UpdateTicked?.Invoke(this, new());
        public void Return() => ReturnedToTitle?.Invoke(this, new());
    }
}
namespace StardewModdingAPI.Events
{
    public class RenderedActiveMenuEventArgs(SpriteBatch b) : EventArgs { public SpriteBatch SpriteBatch { get; } = b; }
    public class ButtonPressedEventArgs(SButton b) : EventArgs { public SButton Button { get; } = b; }
    public class ButtonReleasedEventArgs(SButton b) : EventArgs { public SButton Button { get; } = b; }
    public class UpdateTickedEventArgs : EventArgs { }
    public class ReturnedToTitleEventArgs : EventArgs { }
}
