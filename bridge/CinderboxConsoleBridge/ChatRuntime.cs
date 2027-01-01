using System.Reflection;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxConsoleBridge;

internal sealed class ChatRuntime : IDisposable
{
    private const BindingFlags Instance = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
    private const BindingFlags Static = BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
    private readonly Harmony harmony = new("Mikeyphw.CinderboxConsoleBridge.chat");
    private readonly CommandExecution? execution;
    private readonly Func<IEnumerable<string>> names;
    private readonly Action<string> status;
    private readonly Queue<string> history = new();
    private MethodInfo? addInfo;
    private Func<object?>? currentChat;
    private static ChatRuntime? active;
    internal bool Ready { get; private set; }

    internal ChatRuntime(Assembly assembly, CommandExecution? execution, Func<IEnumerable<string>> names, Action<string> status)
    {
        this.execution = execution;
        this.names = names;
        this.status = status;
        try
        {
            var schat = assembly.GetType("StardewModdingAPI.Framework.SChatBox", true)!;
            var chat = schat.BaseType!;
            if (chat.FullName != "StardewValley.Menus.ChatBox" || active != null) throw new InvalidOperationException();
            var run = schat.GetMethod("runCommand", Instance | BindingFlags.DeclaredOnly, null, [typeof(string)], null);
            addInfo = chat.GetMethod("addInfoMessage", Instance, null, [typeof(string)], null);
            if (run == null || run.ReturnType != typeof(void) || addInfo == null || addInfo.ReturnType != typeof(void))
                throw new MissingMethodException();
            var game = chat.Assembly.GetType("StardewValley.Game1", true)!;
            var field = game.GetField("chatBox", Static);
            var property = game.GetProperty("chatBox", Static);
            if (field != null && chat.IsAssignableFrom(field.FieldType)) currentChat = () => field.GetValue(null);
            else if (property?.GetMethod?.IsStatic == true && chat.IsAssignableFrom(property.PropertyType))
                currentChat = () => property.GetValue(null);
            else throw new MissingMemberException();
            active = this;
            harmony.Patch(run, prefix: new HarmonyMethod(typeof(ChatRuntime).GetMethod(nameof(Prefix), BindingFlags.Static | BindingFlags.NonPublic)!));
            Ready = true;
        }
        catch
        {
            if (active == this) { try { harmony.UnpatchAll(harmony.Id); } catch { } active = null; }
            status("chat_hook_unavailable");
        }
    }

    private static bool Prefix(object __instance, string __0)
    {
        if (!ChatCommandCore.TryExtract(__0, out var command)) return true;
        // Consume our namespace even on failure. Never route it to multiplayer.
        if (active is not { } self) return false;
        try
        {
            if (Context.ScreenId != 0 || !Context.IsWorldReady || !ReferenceEquals(self.currentChat!(), __instance))
            { self.status("chat_context_rejected"); return false; }
            self.Handle(__instance, command);
        }
        catch { self.status("chat_dispatch_failed"); }
        return false;
    }

    private void Handle(object chat, string command)
    {
        // Local informational UI only, never sendChatMessage/receiveChatMessage.
        var weak = new WeakReference<object>(chat);
        bool StillLocal() => Context.IsWorldReady && Context.ScreenId == 0 && weak.TryGetTarget(out var target)
                && ReferenceEquals(currentChat!(), target);
        void Feedback(string line)
        {
            if (StillLocal() && weak.TryGetTarget(out var target))
                addInfo!.Invoke(target, ["[SMAPI] " + ChatCommandCore.Line(line, 200)]);
        }
        if (command.Length == 0 || command.Equals(":help", StringComparison.OrdinalIgnoreCase))
        {
            Feedback("/smapi <command> • /smapi :suggest [prefix] • /smapi :history");
            return;
        }
        if (!ChatCommandCore.Valid(command)) { Feedback("Invalid or overlong SMAPI command."); return; }
        if (command.Equals(":history", StringComparison.OrdinalIgnoreCase))
        {
            Feedback(history.Count == 0 ? "No commands this session." : "Recent: " + string.Join(", ", history.Reverse().Take(8)));
            return;
        }
        if (command.Equals(":suggest", StringComparison.OrdinalIgnoreCase)
            || command.StartsWith(":suggest ", StringComparison.OrdinalIgnoreCase))
        {
            var matches = ChatCommandCore.Suggest(names(), command[8..].Trim());
            Feedback(matches.Length == 0 ? "No matching commands (catalog may be unavailable)." : string.Join(", ", matches.Take(6)));
            if (matches.Length > 6) Feedback(string.Join(", ", matches.Skip(6)));
            return;
        }
        if (execution?.Ready != true) { Feedback("Native SMAPI execution hook unavailable; see log."); return; }
        if (!execution.Submit(Guid.NewGuid().ToString("N"), "chat", command, Feedback, StillLocal))
        { Feedback("SMAPI queue unavailable or busy."); return; }
        history.Enqueue(ChatCommandCore.Name(command));
        if (history.Count > 20) history.Dequeue();
        Feedback("Queued in SMAPI.");
    }

    public void Dispose()
    {
        if (active != this) return;
        Ready = false;
        try { harmony.UnpatchAll(harmony.Id); } catch { }
        active = null;
        history.Clear();
    }
}
