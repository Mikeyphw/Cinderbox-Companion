using System.Reflection;

namespace CinderboxConsoleBridge;

internal sealed class BridgeTransportException(string code) : Exception(code)
{
    internal string Code { get; } = code;
}

// Resolve managed Android APIs from Cinderbox's existing runtime; no runtime
// assemblies are shipped. Cache successful reflection only, so a temporary
// missing context does not poison the bridge for the remainder of the session.
internal static class AndroidBinder
{
    private static Type AndroidType(string name) => Type.GetType(name + ", Mono.Android", false)
        ?? throw new BridgeTransportException("android_runtime_unavailable");
    private static Access? access;
    private sealed class Access
    {
        internal readonly object Resolver, Uri;
        internal readonly Type Bundle;
        internal readonly MethodInfo Put, Get, Call;

        internal Access()
        {
            var app = AndroidType("Android.App.Application");
            var contextProperty = app.GetProperty("Context", BindingFlags.Public | BindingFlags.Static)
                ?? throw new BridgeTransportException("android_api_mismatch");
            var context = contextProperty.GetValue(null)
                ?? throw new BridgeTransportException("android_context_unavailable");
            var resolverProperty = AndroidType("Android.Content.Context").GetProperty("ContentResolver")
                ?? throw new BridgeTransportException("android_api_mismatch");
            Resolver = resolverProperty.GetValue(context)
                ?? throw new BridgeTransportException("android_context_unavailable");
            var uri = AndroidType("Android.Net.Uri");
            var parse = uri.GetMethod("Parse", [typeof(string)])
                ?? throw new BridgeTransportException("android_api_mismatch");
            Uri = parse.Invoke(null, ["content://com.sdvsync.consolecommands"])
                ?? throw new BridgeTransportException("android_api_mismatch");
            Bundle = AndroidType("Android.OS.Bundle");
            Put = Bundle.GetMethod("PutString", [typeof(string), typeof(string)])
                ?? throw new BridgeTransportException("android_api_mismatch");
            Get = Bundle.GetMethod("GetString", [typeof(string)])
                ?? throw new BridgeTransportException("android_api_mismatch");
            Call = AndroidType("Android.Content.ContentResolver").GetMethod("Call", [uri, typeof(string), typeof(string), Bundle])
                ?? throw new BridgeTransportException("android_api_mismatch");
        }
    }

    internal static string FailureCode(Exception error)
    {
        while (error is TargetInvocationException { InnerException: not null } wrapped)
            error = wrapped.InnerException!;
        if (error is BridgeTransportException known) return known.Code;
        return error.GetType().FullName switch
        {
            "Java.Lang.SecurityException" or "System.Security.SecurityException" => "binder_access_denied",
            // Unknown authority, hidden provider or rejected arguments can look alike.
            "Java.Lang.IllegalArgumentException" => "provider_unavailable_or_rejected",
            "Java.Lang.ClassNotFoundException" or "System.TypeLoadException" or "System.IO.FileNotFoundException" => "android_runtime_unavailable",
            "System.MissingMethodException" or "System.MissingMemberException" => "android_api_mismatch",
            "Java.Lang.IllegalStateException" or "Android.OS.DeadObjectException" or "Android.OS.RemoteException" => "binder_unavailable",
            _ => "binder_call_failed"
        };
    }

    internal static string Poll(string request)
    {
        var a = access ??= new Access();
        try
        {
            using var bundle = (IDisposable)Activator.CreateInstance(a.Bundle)!;
            a.Put.Invoke(bundle, ["request", request]);
            using var response = (IDisposable?)a.Call.Invoke(a.Resolver, [a.Uri, "poll_v1", null, bundle]);
            return (string?)a.Get.Invoke(response ?? throw new BridgeTransportException("provider_unavailable_or_rejected"), ["response"])
                ?? throw new BridgeTransportException("empty_provider_reply");
        }
        catch (Exception error)
        {
            // Resolve a fresh Android context/resolver after a provider process
            // dies. Do not retry this request inline; its outcome may be unknown.
            if (FailureCode(error) == "binder_unavailable")
            {
                access = null;
                try { (a.Uri as IDisposable)?.Dispose(); } catch { }
            }
            throw;
        }
    }
}
