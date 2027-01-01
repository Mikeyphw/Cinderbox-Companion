using CinderboxConsoleBridge;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;

internal static class NativeConsoleFixtures
{
    internal static void Run(Action<bool,string> check)
    {
        var model = new NativeConsoleModel();
        model.Append("he");
        check(model.Suggestions(["help", "hello", "debug"]) is ["hello", "help"], "native suggestions");
        model.Record("help"); model.Record("debug"); model.Recall(-1); check(model.Input == "debug", "previous history");
        model.Recall(-1); check(model.Input == "help", "older history");
        model.Recall(1); model.Recall(1); check(model.Input == "", "history end");
        model.Append(new string('a', 1024)); model.Append("b"); check(model.Input.Length == 1024, "input limit");
        model.Backspace(); model.Append("\n"); check(model.Input.Length == 1023, "input controls rejected");
        for (int i = 0; i < 205; i++) model.Add(i.ToString());
        check(model.Activity.Count == 200 && model.Activity[0] == "5", "bounded activity");
        var path = Path.GetTempFileName();
        try
        {
            File.WriteAllText(path, string.Join("\n", Enumerable.Range(0, 10000).Select(i => "line " + i)) + "\npartial");
            var log = NativeConsoleLog.Read(path);
            check(log.Lines.Length == 200 && log.Lines[^1] == "line 9999", "bounded tail and incomplete line");
        }
        finally { File.Delete(path); }

        var gfx = new NativeConsoleGraphics(typeof(FixtureGame), typeof(SpriteBatch));
        check(gfx.View() == new UiRect(0,0,800,600), "viewport");
        check(gfx.Cursor() == (1,2), "UI-space mouse");
        var batch = new SpriteBatch();
        gfx.Fill(batch, new(0,0,100,20), "panel");
        gfx.Text(batch, "hello", 0,0,100);
        check(batch.Calls == 2, "resolved graphics overloads");
        var type = NativeMenuFactory.Build(typeof(FixtureMenu), typeof(SpriteBatch), typeof(Keys), typeof(Buttons), typeof(Rectangle));
        var messages = new List<(string,object?[])>();
        var menu = (FixtureMenu)Activator.CreateInstance(type, new object[] { new Action<string,object?[]>((name,args) => messages.Add((name,args))), 0,0,800,600 })!;
        menu.draw(batch); menu.receiveLeftClick(2,3,true); menu.receiveKeyPress(Keys.A); menu.receiveGamePadButton(Buttons.A);
        menu.receiveScrollWheelAction(-120); menu.gameWindowSizeChanged(new(0,0,1,1), new(0,0,2,2));
        check(menu.width == 800 && menu.height == 600 && menu.Vanilla == 0 && messages.Count == 6 && messages[0].Item1 == "draw"
            && ReferenceEquals(messages[0].Item2[0], batch) && (int)messages[1].Item2[0]! == 2
            && (Keys)messages[2].Item2[0]! == Keys.A, "runtime native subclass dispatch");
        NativeConsoleLifecycleFixtures.Run(check);
        NativeMobileFixtures.Run(check);
        Console.WriteLine("CB_SC10_NATIVE_CONSOLE_FIXTURES_PASS");
    }
}
public class FixtureMenu
{
    public int Vanilla;
    public int xPositionOnScreen, yPositionOnScreen, width, height;
    public FixtureMenu(int x,int y,int w,int h,bool close) { xPositionOnScreen=x; yPositionOnScreen=y; width=w; height=h; }
    public virtual void draw(SpriteBatch b) => Vanilla++;
    public void drawMouse(SpriteBatch b, bool ignoreTransparency=false) { b.Calls++; b.LastDraw = "cursor"; }
    public virtual void receiveLeftClick(int x,int y,bool sound=true) => Vanilla++;
    public virtual void receiveKeyPress(Keys k) => Vanilla++;
    public virtual void receiveGamePadButton(Buttons b) => Vanilla++;
    public virtual void receiveScrollWheelAction(int d) => Vanilla++;
    public virtual void gameWindowSizeChanged(Rectangle a,Rectangle b) => Vanilla++;
}
public static class FixtureGame
{
    public static Rectangle uiViewport = new(0,0,800,600);
    public static SpriteFont smallFont = new();
    public static Texture2D staminaRect = new();
    public static int getMouseX(bool ui=true) => 1;
    public static int getMouseY(bool ui=true) => 2;
}
namespace Microsoft.Xna.Framework
{
    public record struct Rectangle(int X,int Y,int Width,int Height);
    public record struct Vector2(float X,float Y);
    public record struct Color(int R,int G,int B,int A);
}
namespace Microsoft.Xna.Framework.Input
{
    public enum Keys { A, H, E, L, P, Enter, Escape }
    public enum Buttons { A, B }
}
namespace Microsoft.Xna.Framework.Graphics
{
    public class Texture2D { }
    public class SpriteFont
    {
        public IEnumerable<char> Characters => Enumerable.Range(32,95).Select(c=>(char)c);
        public Vector2 MeasureString(string value) => new(value.Length*8,24);
    }
    public class SpriteBatch
    {
        public int Calls;
        public string? LastDraw;
        public void Draw(Texture2D texture, Rectangle rectangle, Color color) { Calls++; LastDraw = "fill"; }
        public void DrawString(SpriteFont font,string text,Vector2 position,Color color) { Calls++; LastDraw = text; }
    }
}
