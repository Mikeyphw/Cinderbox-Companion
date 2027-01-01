using System.Diagnostics;
using System.Reflection;
using System.Threading;

namespace McmCinderboxCompat;

/// <summary>Android WindowInsets sampling on Android's UI thread. Never accesses game objects on that thread.
/// When Android's view ABI is unavailable, the layout planner uses viewport geometry and a conservative safe region.</summary>
internal static class PlatformIme
{
    const BindingFlags Public=BindingFlags.Public|BindingFlags.Instance|BindingFlags.Static;
    static Type? activityOwner, keyboard, rectType, insetsType;
    static FieldInfo? dialog;
    static long lastRequest;
    static int generation,inFlight;
    static bool active;
    static Reading? reading;
    internal sealed record Reading(int Generation,int Bottom,int DisplayHeight,long At,string Source);
    internal static void Configure(Type? game)
    {
        // The supplied Android MonoGame reference exposes Game.Activity and dispatches
        // KeyboardInput.PlatformShow via Activity.RunOnUiThread. No Cinderbox-private names.
        activityOwner=Find("Microsoft.Xna.Framework.Game");
        keyboard=Find("Microsoft.Xna.Framework.Input.KeyboardInput");
        rectType=Find("Android.Graphics.Rect");
        insetsType=Find("Android.Views.WindowInsets+Type");
        var f=keyboard?.GetField("alert",BindingFlags.NonPublic|BindingFlags.Static);
        // Optional MonoGame Android dialog, independently verified in the reference.
        // Not needed for activity insets, viewport measurement or safe-area fallback.
        if(f!=null&&Find("Android.App.Dialog")?.IsAssignableFrom(f.FieldType)==true)dialog=f;
    }
    static Type? Find(string n)=>AppDomain.CurrentDomain.GetAssemblies().Select(a=>a.GetType(n,false)).FirstOrDefault(t=>t!=null);
    // Separate reflection from Bootstrap's main-thread-only cache.
    static object? Get(object? obj,string name)
    {
        if(obj==null)return null;
        var t=obj as Type??obj.GetType();var instance=obj is Type?null:obj;
        return t.GetProperty(name,Public)?.GetValue(instance)??t.GetField(name,Public)?.GetValue(instance);
    }
    static object? Call(object? obj,string name,params object[] args)
    {
        if(obj==null)return null;var t=obj as Type??obj.GetType();var instance=obj is Type?null:obj;
        var method=t.GetMethods(Public).FirstOrDefault(m=>m.Name==name&&m.GetParameters().Length==args.Length&&
            m.GetParameters().Select((p,i)=>p.ParameterType.IsInstanceOfType(args[i])).All(x=>x));
        return method?.Invoke(instance,args);
    }
    static int Int(object? value)=>value==null?0:Convert.ToInt32(value);
    static int P(object? obj,string name)=>Int(Get(obj,name));
    internal static void Begin()
    {
        active=true;Interlocked.Increment(ref generation);Volatile.Write(ref reading,null);
        lastRequest=0;
    }
    internal static void End()
    {
        if(!active)return;
        active=false;Interlocked.Increment(ref generation);Volatile.Write(ref reading,null);
    }
    internal static Reading? Poll()
    {
        if(!active)return null;
        var now=Stopwatch.GetTimestamp();
        if(now-lastRequest>=Stopwatch.Frequency/10&&Interlocked.CompareExchange(ref inFlight,1,0)==0)
        {
            lastRequest=now;int request=Volatile.Read(ref generation);
            try
            {
                // Lazy type resolution covers Android assemblies loaded after mod entry.
                if(activityOwner==null||rectType==null)Configure(null);
                var activity=Get(activityOwner,"Activity");
                var dispatch=activity?.GetType().GetMethod("RunOnUiThread",Public,null,new[]{typeof(Action)},null);
                if(dispatch==null)Interlocked.Exchange(ref inFlight,0);
                else dispatch.Invoke(activity,new object[]{(Action)(()=>ReadOnUiThread(activity!,request))});
            }
            catch{Interlocked.Exchange(ref inFlight,0);}
        }
        var r=Volatile.Read(ref reading);
        return r!=null&&r.Generation==Volatile.Read(ref generation)&&now-r.At<=Stopwatch.Frequency? r:null;
    }
    static void ReadOnUiThread(object activity,int request)
    {
        try
        {
            if(request!=Volatile.Read(ref generation))return;
            var window=Get(activity,"Window");var decor=Get(window,"DecorView");
            var metrics=Get(Get(activity,"WindowManager"),"CurrentWindowMetrics");
            var bounds=Get(metrics,"Bounds");int bottom=P(bounds,"Bottom"),top=P(bounds,"Top");
            int height=bottom-top;
            if(height<=0)
            {
                var dm=Get(Get(activity,"Resources"),"DisplayMetrics");
                height=P(dm,"HeightPixels");bottom=height;top=0;
            }
            if(height<=0)height=P(decor,"Height");
            if(bottom<=0)bottom=height;
            if(height<=0)return;
            int inset=ReadView(decor,height,bottom);
            int metricInset=ReadInsets(Get(metrics,"WindowInsets"),height);
            inset=Math.Max(inset,metricInset);
            // A native dialog may own the IME while Activity.DecorView has zero insets.
            // Use its public Window/DecorView when the standard MonoGame field exists.
            var nativeDialog=dialog?.GetValue(null);
            if(Get(nativeDialog,"IsShowing") is true)
                inset=Math.Max(inset,ReadView(Get(Get(nativeDialog,"Window"),"DecorView"),height,bottom));
            if(inset>0&&request==Volatile.Read(ref generation))
                Volatile.Write(ref reading,new Reading(request,inset,height,Stopwatch.GetTimestamp(),"android-window"));
        }
        catch{/* Geometry plan remains active; do not disable keyboard or touch. */}
        finally{Interlocked.Exchange(ref inFlight,0);}
    }
    static int ReadInsets(object? insets,int height)
    {
        if(insets==null)return 0;
        var mask=Call(insetsType??Find("Android.Views.WindowInsets+Type"),"Ime");
        if(mask==null||Call(insets,"IsVisible",mask) is not true)return 0;
        return Math.Clamp(P(Call(insets,"GetInsets",mask),"Bottom"),0,height);
    }
    static int ReadView(object? view,int height,int bottom)
    {
        if(view==null)return 0;
        int measured=ReadInsets(Get(view,"RootWindowInsets"),height);
        if(measured>0)return measured;
        if(rectType==null||Activator.CreateInstance(rectType) is not object frame)return 0;
        try
        {
            if(view.GetType().GetMethod("GetWindowVisibleDisplayFrame",Public,null,new[]{rectType},null)==null)return 0;
            Call(view,"GetWindowVisibleDisplayFrame",frame);
            int frameBottom=P(frame,"Bottom"),gap=bottom-frameBottom;
            // Exclude navigation/status bars and invalid empty Rects.
            return frameBottom>0&&gap>Math.Max(80,height/6)?Math.Clamp(gap,0,height):0;
        }
        finally{(frame as IDisposable)?.Dispose();}
    }
    internal static (int Safe,string Source) SafeHeight(int viewport,int baseline,int width,int measured,int displayHeight)
    {
        if(viewport<=0)return(0,"unavailable");
        baseline=Math.Max(viewport,baseline);
        int resized=baseline-viewport;
        if(measured>0&&displayHeight>0)
        {
            int physical=(int)Math.Round(Math.Clamp(measured/(double)displayHeight,0,1)*baseline);
            return(Math.Clamp(viewport-Math.Max(0,physical-resized),0,viewport),"android-window");
        }
        if(resized>=Math.Max(48,baseline/12))return(viewport,"viewport-resize");
        // Native task itself is the only required signal. A large reserve prevents the
        // old no-op when the platform exposes neither Insets nor a resized viewport.
        // This is deliberately an estimate, never reported as a measured IME inset.
        double fraction=width>=baseline?0.40:0.48;
        return(Math.Min(viewport,(int)Math.Floor(baseline*fraction)),"safe-area-estimate");
    }
}
