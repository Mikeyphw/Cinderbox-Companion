using System.Reflection;

namespace CinderboxConsoleBridge;

// Resolve managed Android APIs from Cinderbox's existing Mono runtime. No Android runtime
// assemblies are redistributed, and desktop SMAPI cannot accidentally start a transport.
internal static class AndroidBinder
{
    private static Type AndroidType(string name) => Type.GetType(name + ", Mono.Android", true)!;
    private static readonly Lazy<Access> access = new(() => new Access());
    private sealed class Access
    {
        internal readonly object Resolver, Uri;
        internal readonly Type Bundle;
        internal readonly MethodInfo Put, Get, Call;
        internal Access()
        {
            var app = AndroidType("Android.App.Application");
            var context = app.GetProperty("Context", BindingFlags.Public | BindingFlags.Static)!.GetValue(null)!;
            Resolver = AndroidType("Android.Content.Context").GetProperty("ContentResolver")!.GetValue(context)!;
            var uri = AndroidType("Android.Net.Uri");
            Uri = uri.GetMethod("Parse", [typeof(string)])!.Invoke(null, ["content://com.sdvsync.consolecommands"])!;
            Bundle = AndroidType("Android.OS.Bundle");
            Put = Bundle.GetMethod("PutString", [typeof(string), typeof(string)])!;
            Get = Bundle.GetMethod("GetString", [typeof(string)])!;
            Call = AndroidType("Android.Content.ContentResolver").GetMethod("Call", [uri, typeof(string), typeof(string), Bundle])!;
        }
    }
    internal static string Poll(string request)
    {
        var a = access.Value;
        using var bundle = (IDisposable)Activator.CreateInstance(a.Bundle)!;
        a.Put.Invoke(bundle, ["request", request]);
        using var response = (IDisposable?)a.Call.Invoke(a.Resolver, [a.Uri, "poll_v1", null, bundle]);
        return (string?)a.Get.Invoke(response ?? throw new InvalidOperationException("Companion provider unavailable"), ["response"])
            ?? throw new InvalidOperationException("Empty bridge reply");
    }
}
