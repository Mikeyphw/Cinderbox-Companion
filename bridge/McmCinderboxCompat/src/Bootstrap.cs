using System.Collections;
using System.Diagnostics;
using System.Reflection;
using System.Reflection.Emit;
using System.Runtime.CompilerServices;
using HarmonyLib;

namespace McmCinderboxCompat;

public static class Bootstrap
{
    static readonly BindingFlags All = BindingFlags.Public|BindingFlags.NonPublic|BindingFlags.Instance|BindingFlags.Static;
    static Assembly? mcm;
    static object? entry, helper;
    static Harmony? harmony;
    static Type? ui, game, box, joypad, rectangle;
    static Func<int>? getX,getY;
    static MethodInfo? mouseX, mouseY, keyboardShow, zoneSet, zoneRemove, preAdd, preRemove;
    static readonly Dictionary<(Type,string),MemberInfo?> members = new();
    static readonly List<(EventInfo,Delegate)> handlers = new();
    static readonly Dictionary<string,(long Count,long Ticks,long Max)> times = new();
    static readonly HashSet<string> warnings = new();
    static readonly List<string> installed = new();
    static bool active, direct, dispatching, down, ending, beginPending, overlayCapture, keyboardBroken, dropdownDragged;
    static object? capturedDropdown, longTarget;
    static long longStart;
    static bool longConsumed;
    static int dropdownAnchor;
    static Task<string>? orphanKeyboard;
    static int x,y, startX,startY, releaseFrame, ticks, scaleEpoch, callbackThread;
    static object? captureMenu, observedMenu, keyboardBox, keyboardMenu, pendingKeyboard;
    static Task<string>? keyboardTask;
    static bool keyboardFallback;
    static string keyboardInitial = "";
    static string? publishedZone;
    static bool preBound;
    static readonly Func<bool> preHandler = () => active && direct && (down || ending || releaseFrame >= ticks);
    const string Owner = "Mikeyphw.McmCinderboxCompat";
    const string Zone = Owner+".touch";
    const string Ns = "ModernConfigMenu.Framework.";
    static bool Mobile => joypad != null;
    static bool TouchOwns => direct && (down || ending || releaseFrame >= ticks) && (captureMenu != null || overlayCapture);
    static bool MenuTouch => TouchOwns && captureMenu != null;
    static bool OnGameThread => Environment.CurrentManagedThreadId == callbackThread;

    public static void Install(object mod, object modHelper)
    {
        if (active || mcm != null) return;
        entry = mod; helper = modHelper; mcm = mod.GetType().Assembly;
        try
        {
            if (mcm.GetName().Name != "ModernConfigMenu" ||
                mcm.ManifestModule.ModuleVersionId != Guid.Parse("6e336f71-0873-4ac2-bc50-f514b8629bda"))
            { Log("Unexpected MCM assembly identity; original behavior retained."); return; }
            joypad = Find("Cinderbox.Game.Mobile.VirtualJoypad") ?? Find("StardewValley.Mobile.VirtualJoypad");
            if (!Mobile) return;
            callbackThread=Environment.CurrentManagedThreadId;
            ui = M(Ns+"UI.ModernConfigMenuUI"); box = M(Ns+"Controls.CustomTextBox");
            game = Find("StardewValley.Game1");
            if (ui==null || box==null || game==null) throw new MissingMemberException("MCM/game types");
            mouseX=Method(game,"getMouseX",Type.EmptyTypes); mouseY=Method(game,"getMouseY",Type.EmptyTypes);
            if (mouseX?.ReturnType!=typeof(int)||mouseY?.ReturnType!=typeof(int)) throw new MissingMethodException("UI mouse getters");
            getX=mouseX.CreateDelegate<Func<int>>();getY=mouseY.CreateDelegate<Func<int>>();
            rectangle=Find("Microsoft.Xna.Framework.Rectangle");
            var nativeKeyboard=Find("Microsoft.Xna.Framework.Input.KeyboardInput");
            keyboardShow=Method(nativeKeyboard,"Show",typeof(string),typeof(string),typeof(string),typeof(bool));
            if (keyboardShow?.ReturnType!=typeof(Task<string>)) keyboardShow=null;
            if(rectangle!=null)
            {
                zoneSet=Method(joypad,"SetUIExclusionZone",typeof(string),rectangle,typeof(bool))??Method(joypad,"SetUIExclusionZone",typeof(string),rectangle);
                zoneRemove=Method(joypad,"RemoveUIExclusionZone",typeof(string));
            }
            var hook=Find("Cinderbox.Game.Mobile.Hooks.MobileInputHook");
            preAdd=Method(hook,"AddSimplePreInputHandler",typeof(Func<bool>));
            preRemove=Method(hook,"RemoveSimplePreInputHandler",typeof(Func<bool>));
            harmony=new Harmony(Owner); active=true; releaseFrame=-1;
            // Native input admission is all-or-nothing. Desktop and unsupported ABI retain originals.
            if(zoneSet!=null&&zoneRemove!=null)BindTouch();
            else Warn("Native touch disabled: reversible exclusion zone ABI missing.");
            if (direct)
            {
                try
                {
                    Patch(ui,"receiveLeftClick",3,"FilterClick");Patch(ui,"releaseLeftClick",2,"FilterClick");
                    Patch(ui,"receiveRightClick",3,"FilterClick",required:false);
                    Patch(M(Ns+"UI.OnScreenButtonOverlay"),"TryHandleClick",2,"FilterOverlay");
                    Patch(ui,"update",1,"BeforeMenuUpdate","AfterMenuUpdate",final:"UpdateFault");
                    Patch(M(Ns+"Containers.ScrollView"),"ShouldEnableTouchNavigation",0,"NativeTouchEnabled");
                    foreach(var (type,name,count) in new[]{
                        (Ns+"Input.InputRouter","Update",0),
                        (Ns+"Containers.ScrollView","Update",1),
                        (Ns+"Controls.SliderControl","Update",1),
                        (Ns+"Controls.ButtonControl","Draw",1),
                    })
                        Patch(M(type),name,count,trans:"PointerTranspiler", required:false);
                    // Exact additional call sites from the audited build. Do not scan or JIT unrelated MCM methods.
                    foreach(var (type,name,count) in new[]{
                        (Ns+"UI.ModernConfigMenuUI","DrawThemedTooltip",2),
                        (Ns+"Input.InputRouter","HandleScroll",1),
                        (Ns+"Controls.KeybindControl","Update",1),
                        (Ns+"Controls.TextboxControl","get_Tooltip",0),
                        (Ns+"Controls.TextboxControl","Draw",1)})
                        Patch(M(type),name,count,trans:"PointerTranspiler",required:false);
                    installed.Add("MCM-CB01/03/04/06/07: native pointer and ownership");
                }
                catch(Exception ex)
                {
                    Warn("Native input disabled: "+ex.GetBaseException().Message);
                    UnbindTouch();
                    // Inert prefixes/transpilers delegate to the original code when direct=false.
                }
            }
            else Patch(ui,"update",1,"BeforeMenuUpdate","AfterMenuUpdate",final:"UpdateFault",required:false);
            Patch(box,"IsAndroid",0,"IsAndroid",required:false);
            if(keyboardShow!=null)
            {
                Patch(box,"Update",0,"BeforeTextUpdate",required:false);
                installed.Add("MCM-CB02: native keyboard");
            }
            Patch(ui,"cleanupBeforeExit",0,"BeforeExit",required:false);
            Patch(M("ModernConfigMenu.ModEntry"),"OnUpdateTicked",2,"BeforeTick","AfterTick",required:false);
            Patch(M("ModernConfigMenu.ModEntry"),"OnMenuChanged",2,post:"MenuChanged",required:false);
            Performance.Install(mcm,harmony,installed);
            MobileUI.Install(mcm,harmony,installed,game);
            RegisterStatus();
            installed.Add("MCM-INTEROP01–03: exact input identity, optional runtime ABI, ownership/qualification reporting");
            Log("MCM compatibility candidate initialized: "+string.Join("; ",installed)+
                $"; direct={direct}; native keyboard={keyboardShow!=null}; zone={zoneSet!=null && zoneRemove!=null}");
        }
        catch(Exception ex)
        {
            active=false;UnbindTouch();ClearZone();
            try { harmony?.UnpatchAll(Owner); } catch {}
            Warn("Initialization failed, original behavior retained: "+ex.GetBaseException().Message);
        }
    }

    static Type? M(string n)=>mcm?.GetType(n,false);
    static Type? Find(string n)=>AppDomain.CurrentDomain.GetAssemblies().Select(a=>a.GetType(n,false)).FirstOrDefault(t=>t!=null);
    static MethodInfo? Method(Type? t,string n,params Type[] args)=>t?.GetMethod(n,All,null,args,null);
    static MemberInfo? Member(Type t,string n)
    {
        if(members.TryGetValue((t,n),out var v))return v;
        for(Type? c=t;c!=null;c=c.BaseType)
        {
            v=(MemberInfo?)c.GetProperty(n,All|BindingFlags.DeclaredOnly)??c.GetField(n,All|BindingFlags.DeclaredOnly);
            if(v!=null)break;
        }
        return members[(t,n)]=v;
    }
    internal static object? Get(object? obj,string n)
    {
        if(obj==null)return null;
        var t=obj as Type??obj.GetType();var inst=obj is Type?null:obj;
        return Member(t,n) switch {FieldInfo f=>f.GetValue(inst),PropertyInfo p=>p.GetValue(inst),_=>null};
    }
    internal static bool Set(object? obj,string n,object? value)
    {
        if(obj==null)return false;
        var t=obj as Type??obj.GetType();var inst=obj is Type?null:obj;
        switch(Member(t,n)){case FieldInfo f:f.SetValue(inst,value);return true;
            case PropertyInfo p when p.CanWrite:p.SetValue(inst,value);return true;default:return false;}
    }
    internal static object? Invoke(object? obj,string name,params object?[] args)
    {
        if(obj==null)return null;
        var t=obj as Type??obj.GetType();var instance=obj is Type?null:obj;
        var methods=t.GetMethods(All).Where(m=>m.Name==name&&!m.ContainsGenericParameters&&m.GetParameters().Length==args.Length).ToArray();
        foreach(var m in methods)
        {
            if(m.GetParameters().Select((p,i)=>args[i]==null?!p.ParameterType.IsValueType:p.ParameterType.IsInstanceOfType(args[i])).All(v=>v))
                return m.Invoke(instance,args);
        }
        return null;
    }
    internal static double Num(object? v,double fallback=0){try{return v==null?fallback:Convert.ToDouble(v);}catch{return fallback;}}
    static object? Menu()=>Invoke(ui,"GetActiveMenu");
    static bool IsMenu(object? o)=>o!=null&&ui?.IsInstanceOfType(o)==true;
    static object? Overlay()=>Get(entry,"ButtonOverlay");
    static object? Config()=>Get(entry,"Config");
    static void Patch(Type? type,string name,int count,string? pre=null,string? post=null,string? trans=null,string? final=null,bool required=true)
    {
        var matches=type?.GetMethods(All|BindingFlags.DeclaredOnly).Where(m=>m.Name==name&&m.GetParameters().Length==count).ToArray();
        if(matches?.Length!=1)
        {
            if(required)throw new MissingMethodException(type?.FullName,name);
            Warn("Missing optional hook: "+type?.FullName+"."+name);return;
        }
        PatchMethod(matches[0],pre,post,trans,final,required);
    }
    static void PatchMethod(MethodInfo method,string? pre=null,string? post=null,string? trans=null,string? final=null,bool required=true)
    {
        HarmonyMethod? H(string? n)=>n==null?null:new HarmonyMethod(typeof(Bootstrap).GetMethod(n,All)!);
        try { harmony!.Patch(method,H(pre),H(post),H(trans),H(final)); }
        catch(Exception ex){if(required)throw;Warn("Optional hook failed: "+method.Name+": "+ex.GetBaseException().Message);}
    }
    internal static void Log(string msg)
    {
        try
        {
            var monitor=Get(entry,"Monitor");
            var log=monitor?.GetType().GetMethods(All).FirstOrDefault(m=>m.Name=="Log"&&m.GetParameters().Length==2);
            if(log!=null){log.Invoke(monitor,new[]{msg,Enum.Parse(log.GetParameters()[1].ParameterType,"Info")});return;}
        }catch{}
        Console.WriteLine("[MCM-CB] "+msg);
    }
    internal static void Warn(string msg){if(warnings.Add(msg))Log(msg);}
    static void BindTouch()
    {
        var t=Find("Cinderbox.Game.Input.DirectTouchEvents");
        if(t==null)return;
        try
        {
            void Add(string n,Delegate d)
            {
                var e=t.GetEvent(n,All);
                if(e?.EventHandlerType!=d.GetType()||e.GetAddMethod(true)?.IsStatic!=true||e.GetRemoveMethod(true)?.IsStatic!=true)throw new MissingMemberException(n);
                e.AddEventHandler(null,d);handlers.Add((e,d));
            }
            Add("Began",(Action<int,int>)Began);
            Add("Held",(Action<int,int,int>)Held);
            Add("Ended",(Action<int,int,int>)Ended);
            direct=true;
        }catch(Exception ex){UnbindTouch();Warn("DirectTouch unavailable: "+ex.GetBaseException().Message);}
    }
    static void UnbindTouch(){direct=false;foreach(var(e,d)in handlers)try{e.RemoveEventHandler(null,d);}catch{}handlers.Clear();ResetPointer();ClearZone();}
    static (int,int) Normalize(int rawX,int rawY)
    {
        var scale=Num(Get(Get(game,"options"),"uiScale"),1);
        if(!double.IsFinite(scale)||scale<0.1||scale>10)scale=1;
        double uiX=rawX/scale,uiY=rawY/scale;
        if(captureMenu!=null && Get(ui,"ActiveTransform") is object matrix)
        {
            var normal=Num(Get(ui,"ActiveScale"),1);
            double mx=Num(Get(matrix,"M11")),my=Num(Get(matrix,"M22"));
            double tx=Num(Get(matrix,"M41")),ty=Num(Get(matrix,"M42"));
            if(Math.Abs(Num(Get(matrix,"M12")))<0.0001 && Math.Abs(Num(Get(matrix,"M21")))<0.0001 &&
               mx>0.01 && my>0.01 && double.IsFinite(mx+my+tx+ty+normal))
            {
                // InputRouter itself divides by ActiveScale. Feed pre-divided coordinates,
                // so transition scale/translation are inverted exactly once.
                uiX=(uiX-tx)/mx*normal;uiY=(uiY-ty)/my*normal;
            }
        }
        return ((int)Math.Floor(uiX),(int)Math.Floor(uiY));
    }
    static bool InRect(object? rect,int px,int py)
    {
        if(rect==null)return false;
        double l=Num(Get(rect,"X")),t=Num(Get(rect,"Y")),w=Num(Get(rect,"Width")),h=Num(Get(rect,"Height"));
        return w>0&&h>0&&px>=l&&py>=t&&px<l+w&&py<t+h;
    }
    static object? ButtonBounds(int? px=null,int? py=null)
    {
        var ov=Overlay();if(ov==null)return null;
        var owner=Get(game,"activeClickableMenu");var cfg=Config();
        // DrawTitleButton/DrawGameMenuButton already calculate and publish these exact
        // hitboxes. Never repeat their long mod-registry/reflection searches every tick.
        object? r=null;
        if(owner?.GetType().Name=="TitleMenu"&&Get(owner,"subMenu")==null&&Get(cfg,"ShowTitleScreenButton") is true)
            r=Get(ov,"CurrentTitleButtonBounds");
        else if(owner?.GetType().Name=="GameMenu"&&Get(cfg,"ShowGameMenuButton") is true)
            r=Get(ov,"CurrentGameMenuButtonBounds");
        return r!=null&&(!px.HasValue||InRect(r,px.Value,py!.Value))?r:null;
    }
    static void Began(int rx,int ry)
    {
        if(!active||!direct||!OnGameThread||down||ending||keyboardTask!=null)return;
        try
        {
            var m=Menu();
            captureMenu=IsMenu(m)?m:null;
            MobileUI.CancelTip(captureMenu);
            (x,y)=Normalize(rx,ry);startX=x;startY=y;
            overlayCapture=captureMenu==null&&ButtonBounds(x,y)!=null;
            if(captureMenu==null&&!overlayCapture)return;
            capturedDropdown=null;dropdownDragged=false;dropdownAnchor=y;
            if(captureMenu!=null&&Get(captureMenu,"ActiveDropdownOverlay") is object dropdown&&Get(dropdown,"IsScrollable") is true)
            {
                var scale=Num(Get(ui,"ActiveScale"),1);
                int lx=(int)(x/Math.Max(0.1,scale)),ly=(int)(y/Math.Max(0.1,scale));
                if(InRect(Get(dropdown,"Bounds"),lx,ly)&&!InRect(Invoke(dropdown,"GetScrollbarTrackBounds"),lx,ly))
                    capturedDropdown=dropdown;
            }
            longTarget=captureMenu!=null&&capturedDropdown==null?MobileUI.TouchTarget(captureMenu,x,y,Math.Max(.1,Num(Get(ui,"ActiveScale"),1))):null;
            longStart=Stopwatch.GetTimestamp();longConsumed=false;
            down=true;beginPending=captureMenu!=null&&capturedDropdown==null;ending=false;releaseFrame=-1;
        }catch(Exception ex){ResetPointer();Warn("Touch begin: "+ex.GetBaseException().Message);}
    }
    static void Held(int rx,int ry,int _)
    {
        if(!down||!OnGameThread)return;
        (x,y)=Normalize(rx,ry);
    }
    static void Ended(int rx,int ry,int _)
    {
        if(!down||!OnGameThread)return;
        (x,y)=Normalize(rx,ry);ending=true;
        // Keep the down state until the original scroll/slider update sees the final coordinates.
    }
    static void ResetPointer()
    {
        down=ending=beginPending=overlayCapture=dispatching=false;
        captureMenu=null;capturedDropdown=null;longTarget=null;longConsumed=false;dropdownDragged=false;releaseFrame=-1;
    }
    static bool FilterClick()=>!active||!MenuTouch||dispatching;
    static bool FilterOverlay(ref bool __result)
    {
        if(!active||!TouchOwns||dispatching)return true;
        __result=true;return false;
    }
    static int PointerX()=>MenuTouch?x:getX!();
    static int PointerY()=>MenuTouch?y:getY!();
    delegate TButton ReadButton<TState,TButton>(ref TState state);
    static class ButtonReader<TState,TButton>{internal static readonly ReadButton<TState,TButton> Read=typeof(TState).GetProperty("LeftButton",All)!.GetMethod!.CreateDelegate<ReadButton<TState,TButton>>();}
    static TButton PointerButton<TState,TButton>(ref TState state)
    {
        if(MenuTouch)return (TButton)Enum.ToObject(typeof(TButton),down&&!longConsumed&&longTarget==null?1:0);
        return ButtonReader<TState,TButton>.Read(ref state);
    }
    static MethodInfo? PointerReplacement(MethodInfo m)
    {
        if(m==mouseX)return typeof(Bootstrap).GetMethod(nameof(PointerX),All);
        if(m==mouseY)return typeof(Bootstrap).GetMethod(nameof(PointerY),All);
        if(m.DeclaringType?.FullName=="Microsoft.Xna.Framework.Input.MouseState"&&m.Name=="get_LeftButton"&&m.DeclaringType.IsValueType&&m.ReturnType.IsEnum)
            return typeof(Bootstrap).GetMethod(nameof(PointerButton),All)!.MakeGenericMethod(m.DeclaringType,m.ReturnType);
        return null;
    }
    static IEnumerable<CodeInstruction> PointerTranspiler(IEnumerable<CodeInstruction> codes)
    {
        foreach(var c in codes)
        {
            if((c.opcode==OpCodes.Call||c.opcode==OpCodes.Callvirt)&&c.operand is MethodInfo m&&PointerReplacement(m) is MethodInfo replacement)
            { c.opcode=OpCodes.Call;c.operand=replacement; }
            yield return c;
        }
    }
    static bool NativeTouchEnabled(ref bool __result)
    {
        if(!MenuTouch)return true;__result=true;return false;
    }
    static bool IsAndroid(ref bool __result){if(!active||!Mobile)return true;__result=true;return false;}
    static void BeforeMenuUpdate(object __instance,ref long __state)
    {
        __state=Stopwatch.GetTimestamp();if(!active)return;
        try
        {
            if(!ReferenceEquals(observedMenu,__instance)){observedMenu=__instance;scaleEpoch++;Performance.MenuOpened(__instance);}
            if(captureMenu!=null&&!ReferenceEquals(captureMenu,__instance))ResetPointer();
            if(longTarget!=null&&ReferenceEquals(captureMenu,__instance))
            {
                var scale=Math.Max(.1,Num(Get(ui,"ActiveScale"),1));
                int gesture=MobileUI.Gesture(Stopwatch.GetElapsedTime(longStart).TotalMilliseconds,x-startX,y-startY,scale,ending);
                if(gesture==2){longConsumed=MobileUI.LongPress(__instance,longTarget,x,y,scale);if(longConsumed)beginPending=false;longTarget=null;}
                else if(gesture==1)longTarget=null;
            }
            if(beginPending&&longTarget==null&&!longConsumed&&ReferenceEquals(captureMenu,__instance))
            {
                beginPending=false;dispatching=true;
                try{Invoke(__instance,"receiveLeftClick",startX,startY,true);}finally{dispatching=false;}
            }
            if(capturedDropdown!=null)
            {
                if(!ReferenceEquals(capturedDropdown,Get(__instance,"ActiveDropdownOverlay")))ResetPointer();
                else
                {
                    var scale=Math.Max(0.1,Num(Get(ui,"ActiveScale"),1));
                    if(Math.Abs(y-startY)>12*scale)dropdownDragged=true;
                    var threshold=36*scale;
                    if(dropdownDragged&&Math.Abs(y-dropdownAnchor)>=threshold)
                    {
                        var dir=y<dropdownAnchor?-1:1;
                        int steps=Math.Min(8,(int)(Math.Abs(y-dropdownAnchor)/threshold));
                        for(int i=0;i<steps;i++)Invoke(capturedDropdown,"Scroll",dir);
                        dropdownAnchor+=(int)(dir*steps*threshold);
                    }
                }
            }
            // Release state is exposed only after one held final-position update.
            Performance.BeforeUpdate(__instance);
        }catch(Exception ex){ResetPointer();Warn("MCM input update: "+ex.GetBaseException().Message);}
    }
    static void AfterMenuUpdate(object __instance,long __state)
    {
        Record("menu.update",__state);if(!active)return;
        try
        {
            if(ending&&ReferenceEquals(captureMenu,__instance))
            {
                down=false;releaseFrame=ticks+1;dispatching=true;
                try
                {
                    if(capturedDropdown!=null)
                    {
                        if(!dropdownDragged&&ReferenceEquals(capturedDropdown,Get(__instance,"ActiveDropdownOverlay")))
                            Invoke(__instance,"receiveLeftClick",x,y,true);
                    }
                    else if(!longConsumed) Invoke(__instance,"releaseLeftClick",x,y);
                }
                finally{dispatching=false;ending=false;capturedDropdown=null;}
            }
            Performance.AfterUpdate(__instance);
            MobileUI.Update(__instance,down,longTarget!=null,keyboardTask!=null?keyboardBox:null);
        }catch(Exception ex){ResetPointer();Warn("MCM release: "+ex.GetBaseException().Message);}
    }
    static Exception? UpdateFault(Exception? __exception){if(__exception!=null)ResetPointer();return __exception;}
    static bool BeforeTick()
    {
        // The stock tick handler only inspects options/title menus. Never suppress an eligible menu.
        if(!active)return true;
        var menu=Get(game,"activeClickableMenu");
        return menu!=null&&(menu.GetType().Name is "TitleMenu" or "GameMenu" or "OptionsPage");
    }
    static void AfterTick()
    {
        if(!active)return;
        // A postfix executes even for a skipped original.
        ticks++;
        try
        {
            var m=Menu();
            if(captureMenu!=null&&!ReferenceEquals(captureMenu,m))ResetPointer();
            if(overlayCapture&&ending)
            {
                down=false;ending=false;releaseFrame=ticks+1;dispatching=true;
                try
                {
                    if(Math.Abs(x-startX)<16&&Math.Abs(y-startY)<16&&ButtonBounds(x,y)!=null)
                        Invoke(Overlay(),"TryHandleClick",x,y);
                }
                finally{dispatching=false;}
            }
            if(!down&&!ending&&ticks>releaseFrame)ResetPointer();
            if(!IsMenu(m)&&observedMenu!=null){observedMenu=null;Performance.MenuClosed();MobileUI.Closed();}
            if(keyboardTask!=null&&!ReferenceEquals(keyboardMenu,m))CancelKeyboard();
            if(orphanKeyboard?.IsCompleted==true){if(orphanKeyboard.IsFaulted)_=orphanKeyboard.Exception;orphanKeyboard=null;}
            if(direct)PublishZone(m);
            MobileUI.Idle(IsMenu(m),Performance.Drawing);
        }catch(Exception ex){UnbindTouch();Warn("MCM touch disabled after tick failure: "+ex.GetBaseException().Message);}
    }
    static void MenuChanged(){if(active&&!ReferenceEquals(captureMenu,Menu())&&captureMenu!=null)ResetPointer();}
    static void BeforeExit(){ResetPointer();CancelKeyboard();ClearZone();Performance.MenuClosed();MobileUI.Closed();observedMenu=null;}
    static void PublishZone(object? menu)
    {
        if(zoneSet==null||zoneRemove==null||rectangle==null)return;
        object? rect;
        if(IsMenu(menu))
        {
            var device=Get(Get(game,"graphics"),"GraphicsDevice");var vp=Get(device,"Viewport");
            int w=(int)Num(Get(vp,"Width")),h=(int)Num(Get(vp,"Height"));
            if(w<=0||h<=0){ClearZone();return;}
            // A viewport-derived rectangle is already raw physical coordinates.
            rect=Activator.CreateInstance(rectangle,0,0,w,h);
        }
        else
        {
            var b=ButtonBounds();
            if(b==null){ClearZone();return;}
            double scale=Num(Get(Get(game,"options"),"uiScale"),1);
            if(!double.IsFinite(scale)||scale<=0)scale=1;
            rect=Activator.CreateInstance(rectangle,(int)Math.Floor(Num(Get(b,"X"))*scale),(int)Math.Floor(Num(Get(b,"Y"))*scale),
                (int)Math.Ceiling(Num(Get(b,"Width"))*scale),(int)Math.Ceiling(Num(Get(b,"Height"))*scale));
        }
        string key=rect!.ToString()!;
        if(key!=publishedZone)
        {
            zoneSet.Invoke(null,zoneSet.GetParameters().Length==3?new object[]{Zone,rect,true}:new object[]{Zone,rect});
            publishedZone=key;
        }
        if(!preBound&&preAdd!=null&&preRemove!=null){preAdd.Invoke(null,new object[]{preHandler});preBound=true;}
    }
    static void ClearZone()
    {
        if(publishedZone!=null){try{zoneRemove?.Invoke(null,new object[]{Zone});}catch{}publishedZone=null;}
        if(preBound){try{preRemove?.Invoke(null,new object[]{preHandler});}catch{}preBound=false;}
    }
    static bool BeforeTextUpdate(object __instance)
    {
        if(!active||keyboardShow==null||keyboardBroken)return true;
        try
        {
            if(keyboardFallback&&ReferenceEquals(pendingKeyboard,__instance))
            {keyboardFallback=false;pendingKeyboard=null;return true;}
            if(keyboardTask!=null)
            {
                if(!ReferenceEquals(keyboardBox,__instance))return true;
                if(!keyboardTask.IsCompleted)return false;
                var task=keyboardTask;
                var same=ReferenceEquals(keyboardMenu,Menu());
                MobileUI.KeyboardClosed();keyboardTask=null;keyboardBox=null;keyboardMenu=null;
                Set(__instance,"IsEditingInVirtualKeyboard",false);
                if(same&&task.Status==TaskStatus.RanToCompletion&&task.Result!=null)
                {
                    Set(__instance,"Text",task.Result);Set(__instance,"CaretIndex",task.Result.Length);
                    CompleteNativeSelection(__instance);
                    return true;
                }
                if(task.IsFaulted){_=task.Exception;Warn("Native IME failed; using original keyboard.");Set(__instance,"ShowVirtualKeyboard",true);keyboardFallback=true;pendingKeyboard=__instance;}
                else if(same)CompleteNativeSelection(__instance);
                return true;
            }
            if(Get(__instance,"ShowVirtualKeyboard") is not true||!IsMenu(Menu()))return true;
            if(orphanKeyboard!=null&&!orphanKeyboard.IsCompleted)return false;
            keyboardInitial=Get(__instance,"Text") as string??"";
            MobileUI.KeyboardOpening(Menu());
            keyboardTask=keyboardShow.Invoke(null,new object[]{"Modern Config Menu","Enter text",keyboardInitial,false}) as Task<string>;
            if(keyboardTask==null){MobileUI.KeyboardClosed();keyboardBroken=true;return true;}
            keyboardBox=__instance;keyboardMenu=Menu();
            Set(__instance,"ShowVirtualKeyboard",false);Set(__instance,"IsEditingInVirtualKeyboard",true);
            return false;
        }catch(Exception ex){keyboardBroken=true;CancelKeyboard();Warn("Native IME unavailable: "+ex.GetBaseException().Message);return true;}
    }
    static void CompleteNativeSelection(object textbox)
    {
        // TextboxControl.Update reselects whenever the dispatcher doesn't own its focused
        // textbox. Register through MCM's non-virtual overload to prevent an IME reopen loop.
        var select=Method(textbox.GetType(),"SelectMe",typeof(bool?));
        if(select==null)throw new MissingMethodException("CustomTextBox.SelectMe(bool?)");
        select.Invoke(textbox,new object[]{false});
        Set(textbox,"ShowVirtualKeyboard",false);
    }
    static void CancelKeyboard()
    {
        if(keyboardBox!=null)try{Set(keyboardBox,"IsEditingInVirtualKeyboard",false);}catch{}
        if(keyboardTask!=null&&!keyboardTask.IsCompleted)orphanKeyboard=keyboardTask;
        else if(keyboardTask?.IsFaulted==true)_=keyboardTask.Exception;
        MobileUI.KeyboardClosed();keyboardBox=keyboardMenu=null;keyboardTask=null;pendingKeyboard=null;keyboardFallback=false;
    }
    internal static void Record(string key,long start)
    {
        if(start==0)return;
        long elapsed=Stopwatch.GetTimestamp()-start;
        lock(times){times.TryGetValue(key,out var p);times[key]=(p.Count+1,p.Ticks+elapsed,Math.Max(p.Max,elapsed));}
    }
    static void RegisterStatus()
    {
        try
        {
            var cmds=Get(helper,"ConsoleCommands");
            Invoke(cmds,"Add","mcm_cb_status","Show MCM Cinderbox qualification counters.",(Action<string,string[]>)Status);
        }catch(Exception ex){Warn("Command registration: "+ex.GetBaseException().Message);}
    }
    static void Status(string command,string[] args)
    {
        Log($"direct={direct}; keyboard={keyboardShow!=null&&!keyboardBroken}; zone={publishedZone!=null}; MCM menu={IsMenu(Menu())}; warnings={warnings.Count}; scale epoch={scaleEpoch}");
        Log(string.Join("; ",installed));
        try
        {
            var methods=harmony?.GetPatchedMethods().ToArray()??Array.Empty<MethodBase>();
            int owned=0,shared=0;
            foreach(var method in methods)
            {
                var info=Harmony.GetPatchInfo(method);
                if(info?.Owners.Contains(Owner)!=true)continue;
                owned++;
                if(info.Owners.Any(o=>o!=Owner)){shared++;Log($"Shared Harmony target: {method.DeclaringType?.Name}.{method.Name} [{string.Join(",",info.Owners)}]");}
            }
            Log($"Harmony ownership: {owned} MCM/guarded-font targets; {shared} shared. No external owner removed.");
        }catch(Exception ex){Warn("Ownership diagnostics: "+ex.GetBaseException().Message);}
        lock(times)foreach(var(k,v)in times)Log($"{k}: count={v.Count}, mean={v.Ticks*1000d/Stopwatch.Frequency/v.Count:F2}ms, max={v.Max*1000d/Stopwatch.Frequency:F2}ms");
        Performance.Status();MobileUI.Status();
    }
}
