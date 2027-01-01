using System.Runtime.CompilerServices;
using CinderboxConsoleBridge;
using StardewModdingAPI.Framework;

internal static class ExecutionFixtures
{
    internal static void Run(Action<bool, string> check)
    {
        check(ChatCommandCore.TryExtract("smapi help", out var raw) && raw == "help", "local command");
        check(ChatCommandCore.TryExtract("/SMAPI debug \"two words\"", out raw) && raw == "debug \"two words\"", "quotes preserved");
        check(!ChatCommandCore.TryExtract("smapiother help", out _) && !ChatCommandCore.TryExtract("help", out _), "vanilla namespace");
        check(!ChatCommandCore.Valid("help\nother"), "control rejection");
        check(ChatCommandCore.Suggest(["Help", "hello", "help", "debug"], "he").Length == 2, "suggestions");
        var manager = new CommandManager();
        var queue = new Queue<string>();
        var receipts = new List<(string, string, string)>();
        var statuses = new List<string>();
        using var execution = new CommandExecution(typeof(CommandManager).Assembly, manager, queue.Enqueue,
            (id, source, outcome) => receipts.Add((id, source, outcome)), statuses.Add);
        check(execution.Ready && execution.OutputReady, "actual Harmony hooks: " + string.Join(",", statuses));
        var chat = new SChatBox();
        StardewValley.Game1.chatBox = chat;
        using var chatRuntime = new ChatRuntime(typeof(SChatBox).Assembly, execution, () => ["help", "throws"], statuses.Add);
        check(chatRuntime.Ready, "chat hook: " + string.Join(",", statuses));
        chat.Run("vanilla");
        check(chat.Vanilla == 1, "unrelated slash command untouched");
        chat.receiveChatMessage("smapi throws");
        check(queue.Count == 0, "remote messages never submit");
        chat.Run("smapi :suggest h");
        check(chat.Lines.Any(x => x.Contains("help")), "suggestions rendered locally");
        chat.Run("smapi help \"two words\"");
        check(queue.Count == 1 && manager.Invoked == 0, "deferred native dispatch");
        string ticket = queue.Dequeue();
        check(manager.TryParse(ticket, out var name, out var args, out var command, out _), "native parser sees original text");
        check(name == "help" && args is ["two words"] && command != null, "native parser out parameters preserved");
        command!.Callback(name!, args!);
        command.Callback(name!, args!);
        check(manager.Invoked == 1 && receipts.Last().Item3 == "callback_returned", "exactly once native callback");
        check(chat.Lines.Any(x => x.Contains("fixture output")), "local captured output");
        check(!manager.TryParse(ticket, out _, out _, out _, out _), "ticket replay cannot execute");
        check(manager.TryParse("help \"two words\"", out name, out args, out command, out var screen)
            && name == "help" && args is ["two words"] && command != null && screen == 0,
            "unrelated native command out parameters remain untouched");
        chat.Run("smapi :history");
        check(chat.Lines.Any(x => x.Contains("Recent: help")), "history");
        chat.Run("smapi missing");
        check(!manager.TryParse(queue.Dequeue(), out _, out _, out _, out _)
            && receipts.Last().Item3 == "parse_rejected", "unknown command receipt");
        chat.Run("smapi other-screen");
        check(!manager.TryParse(queue.Dequeue(), out _, out _, out _, out _)
            && receipts.Last().Item3 == "screen_rejected", "remote screen rejected");
        chat.Run("smapi throws");
        check(manager.TryParse(queue.Dequeue(), out name, out args, out command, out _), "throwing parsed");
        try { command!.Callback(name!, args!); throw new Exception("expected native exception"); }
        catch (InvalidOperationException) { }
        check(receipts.Last().Item3 == "callback_failed", "native exception preserved");
        StardewModdingAPI.Context.ScreenId = 1;
        chat.Run("smapi help");
        check(queue.Count == 0, "secondary screen rejected");
        StardewModdingAPI.Context.ScreenId = 0;
        new SChatBox().Run("smapi help");
        check(queue.Count == 0, "inactive chat rejected");
        check(execution.Submit("companion-id", "companion", "help"), "independent companion");
        check(manager.TryParse(queue.Dequeue(), out name, out args, out command, out _), "companion parsed");
        command!.Callback(name!, args!);
        check(receipts.Last() == ("companion-id", "companion", "callback_returned"), "companion outcome correlation");
        check(execution.Submit("console-id", "console", "other-screen"), "console command queued");
        check(!manager.TryParse(queue.Dequeue(), out _, out _, out _, out _)
            && receipts.Last() == ("console-id", "console", "screen_rejected"), "console primary screen isolation");
        StardewModdingAPI.Context.IsWorldReady = false;
        check(execution.Submit("title-id", "console", "help", stillLocal: () => true), "title native submit");
        check(manager.TryParse(queue.Dequeue(), out name, out args, out command, out _), "title command parsed");
        command!.Callback(name!, args!);
        check(receipts.Last() == ("title-id", "console", "callback_returned"), "title native callback");
        check(execution.Submit("closed-id", "console", "help", stillLocal: () => false), "closed menu ticket");
        check(manager.TryParse(queue.Dequeue(), out name, out args, out command, out _), "closed menu parsed");
        command!.Callback(name!, args!);
        check(receipts.Last() == ("closed-id", "console", "screen_rejected"), "closed menu cannot execute");
        StardewModdingAPI.Context.IsWorldReady = true;
        Console.WriteLine("CB_SC03_SC09_HARMONY_FIXTURES_PASS");
    }
}

namespace StardewModdingAPI
{
    public enum LogLevel { Info }
    public static class Context
    {
        public static bool IsWorldReady { get; set; } = true;
        public static bool IsPlayerFree { get; set; } = true;
        public static int ScreenId { get; set; }
    }
}
namespace StardewValley
{
    public static class Game1
    {
        public static FixtureOptions options = new();
        public sealed class FixtureOptions { public float uiScale = 1; }
        public static Menus.ChatBox? chatBox;
        public static Menus.IClickableMenu? activeClickableMenu;
        public static Microsoft.Xna.Framework.Rectangle uiViewport = new(0,0,800,600);
        public static Microsoft.Xna.Framework.Graphics.SpriteFont smallFont = new();
        public static Microsoft.Xna.Framework.Graphics.Texture2D staminaRect = new();
        public static int CursorX = 20, CursorY = 20;
        public static int getMouseX(bool ui=false) => ui ? CursorX : 2000;
        public static int getMouseY(bool ui=false) => ui ? CursorY : 2000;
    }
}
namespace StardewValley.Menus
{
    public class ChatBox
    {
        public readonly List<string> Lines = [];
        public int Vanilla;
        public void addInfoMessage(string message) => Lines.Add(message);
        protected virtual void runCommand(string command) => Vanilla++;
        public void Run(string command) => runCommand(command);
        public virtual void receiveChatMessage(string message) { }
    }
}
namespace StardewModdingAPI.Framework
{
    public sealed class SChatBox : StardewValley.Menus.ChatBox
    {
        [MethodImpl(MethodImplOptions.NoInlining)]
        protected override void runCommand(string command) => base.runCommand(command);
    }
    public sealed class Monitor
    {
        [MethodImpl(MethodImplOptions.NoInlining)]
        public void Log(string message, StardewModdingAPI.LogLevel level = StardewModdingAPI.LogLevel.Info) { }
    }
    public sealed class Command(object? mod, string name, string documentation, Action<string, string[]> callback)
    {
        public object? Mod { get; } = mod;
        public string Name { get; } = name;
        public string Documentation { get; } = documentation;
        public Action<string, string[]> Callback { get; } = callback;
    }
    public sealed class CommandManager
    {
        public int Invoked;
        [MethodImpl(MethodImplOptions.NoInlining)]
        public bool TryParse(string? input, out string? name, out string[]? args, out Command? command, out int screenId)
        {
            name = input?.Split(' ')[0]; args = []; command = null; screenId = 0;
            if (name is not ("help" or "throws" or "other-screen")) return false;
            if (name == "other-screen") screenId = 1;
            if (input!.Contains("\"two words\"")) args = ["two words"];
            command = new(null, name, "", (n, a) => {
                Invoked++;
                new Monitor().Log("fixture output");
                if (n == "throws") throw new InvalidOperationException("fixture");
            });
            return true;
        }
    }
}
