using System.Collections;
using System.Diagnostics;
using System.Reflection;
using System.Reflection.Emit;
using System.Runtime.CompilerServices;
using HarmonyLib;

namespace McmCinderboxCompat;

internal static class MobileUI
{
    const BindingFlags All=BindingFlags.Public|BindingFlags.NonPublic|BindingFlags.Instance|BindingFlags.Static;
    const string N="ModernConfigMenu.Framework.";
    static Type? panel,button,menuType,routerType,fontManager,game;
    static MethodInfo? sidebarBuild,hitTest;
    static bool virtualReady,navReady,fontsReady;
    static readonly Guid FontMvid=Guid.Parse("ee3363f7-957d-4535-bb06-c2cfd5975072");
    static int windows,rowsBuilt,navChanges,imeChanges,longPresses,atlasPages;
    static long atlasBytes;
    static int idle;
    static bool evictionPending;
    static readonly ConditionalWeakTable<object,State> states=new();
    sealed class State
    {
        public object? Layout,Root,Toggle,Main,Side,SideLayout,MainLayout,Scroll,SettingsScroll;
        public int Total,First,Count,Stride=48,MainWidth,MainX,MainLayoutWidth,SettingsWidth,SideHeight,SideScrollHeight;
        public bool Collapsed,Initialized,ForceFull,Recycling,VirtualFailed,UserNavChoice;
        public object? BaseOffset,ImeRoot,TipTarget;
        public long TipUntil;
        public int Shift,ViewportBefore;
    }
    static State S(object menu)=>states.GetValue(menu,_=>new());
    static object? G(object? o,string n)=>Bootstrap.Get(o,n);
    static bool W(object? o,string n,object? v)=>Bootstrap.Set(o,n,v);
    static int I(object? o,string n,int fallback=0)=>(int)Bootstrap.Num(G(o,n),fallback);
    static object? V(object? o,string n,params object?[] a)=>Bootstrap.Invoke(o,n,a);
    static void Dirty(object? o)=>V(o,"MarkDirtyLayout");
    static void Resolve(object? root){Dirty(root);V(root,"ResolveLayout",true);}
    static object? FirstChild(object? o)=>G(o,"Children") is IList c&&c.Count>0?c[0]:null;
    static object? Point(object? o,int x,int y)=>G(o,"LocalOffset") is object p?Activator.CreateInstance(p.GetType(),x,y):null;
    static void Offset(object? o,int x,int y){if(Point(o,x,y) is object p)W(o,"LocalOffset",p);}
    static void Visible(object? o,bool visible)
    {if(G(o,"Visibility") is Enum e)W(o,"Visibility",Enum.ToObject(e.GetType(),visible?0:2));}
    static MethodInfo? Method(Type? t,string n,int c)=>t?.GetMethods(All|BindingFlags.DeclaredOnly).SingleOrDefault(m=>m.Name==n&&m.GetParameters().Length==c);
    static bool Patch(Harmony h,MethodInfo? m,string? pre=null,string? post=null,string? trans=null)
    {
        if(m==null)return false;
        HarmonyMethod? H(string? n)=>n==null?null:new HarmonyMethod(typeof(MobileUI).GetMethod(n,All)!);
        try{h.Patch(m,H(pre),H(post),H(trans));return true;}
        catch(Exception e){Bootstrap.Warn("Mobile UI hook "+m.Name+": "+e.GetBaseException().Message);return false;}
    }
    internal static void Install(Assembly a,Harmony h,List<string> installed,Type? g)
    {
        game=g;menuType=a.GetType(N+"UI.ModernConfigMenuUI");panel=a.GetType(N+"Core.Panel");button=a.GetType(N+"Controls.ButtonControl");
        routerType=a.GetType(N+"Input.InputRouter");hitTest=Method(routerType,"HitTest",2);
        fontManager=a.GetType(N+"UI.FontManager");
        Patch(h,Method(menuType,"FindHoveredTooltip",1),pre:nameof(PinnedTooltip));
        sidebarBuild=Method(menuType,"BuildSidebarModList",0);
        if(panel!=null&&sidebarBuild!=null)
            virtualReady=Patch(h,sidebarBuild,post:nameof(SidebarBuilt),trans:nameof(SliceIL));
        navReady=button!=null&&Patch(h,Method(menuType,"RebuildUI",0),post:nameof(Rebuilt));
        Patch(h,Method(menuType,"NavigateGamepadSpatial",2),pre:nameof(Gamepad));
        Patch(h,Method(menuType,"receiveGamePadButton",1),pre:nameof(Gamepad));
        fontsReady=fontManager!=null&&Method(fontManager,"InvalidateFontCache",0)!=null;
        if(virtualReady)installed.Add("MCM-PERF02: bounded sidebar row construction and scroll recycling");
        if(navReady)installed.Add("MCM-CB05: responsive collapsible navigation");
        if(hitTest!=null)installed.Add("MCM-CB: dedicated long press");
        installed.Add("MCM-CB: keyboard insets (runtime probe + resized viewport)");
        if(fontsReady)installed.Add("MCM-PERF06: idle owned font atlas eviction");
    }
    // Exact filtered List<(int,RegisteredMod,int)> enumeration, after stock sorting.
    static IEnumerable<CodeInstruction> SliceIL(IEnumerable<CodeInstruction> source)
    {
        var codes=source.ToList();
        var matches=codes.Where(c=>c.operand is MethodInfo m&&m.Name=="GetEnumerator"&&m.DeclaringType is Type t&&t.IsGenericType&&t.GetGenericTypeDefinition()==typeof(List<>)&&
            t.GetGenericArguments()[0] is Type item&&item.IsGenericType&&item.GetGenericTypeDefinition()==typeof(ValueTuple<,,>)&&item.GetGenericArguments()[0]==typeof(int)&&item.GetGenericArguments()[1].FullName==N+"Models.RegisteredMod"&&item.GetGenericArguments()[2]==typeof(int)).ToArray();
        if(matches.Length!=1)throw new InvalidOperationException("Expected one exact sorted sidebar enumerator");
        var match=matches[0];var type=((MethodInfo)match.operand).DeclaringType!.GetGenericArguments()[0];
        var load=new CodeInstruction(OpCodes.Ldarg_0);
        load.labels.AddRange(match.labels);match.labels.Clear();
        if(match.blocks.Count!=0)throw new InvalidOperationException("Unexpected sidebar EH boundary");
        codes.InsertRange(codes.IndexOf(match),new[]{load,new CodeInstruction(OpCodes.Call,typeof(MobileUI).GetMethod(nameof(Slice),All)!.MakeGenericMethod(type))});
        return codes;
    }
    internal static (int First,int Count) Range(int total,int offset,int height,int stride)
    {
        stride=Math.Max(1,stride);total=Math.Max(0,total);
        int visible=Math.Max(1,(int)Math.Ceiling(Math.Max(1,height)/(double)stride)+1);
        int start=Math.Clamp(offset/stride,0,Math.Max(0,total-visible));
        int first=Math.Max(0,start-8);
        return (first,Math.Min(total-first,visible+16));
    }
    static int ViewHeight(object menu,State s)
    {
        var view=G(menu,"ModScrollView");
        return ReferenceEquals(G(view,"Content"),s.Layout)||! (G(menu,"IsRebuildingUI") is true)
            ?Math.Max(120,I(view,"Height",I(menu,"height",480)-172)):Math.Max(120,I(menu,"height",480)-172);
    }
    static List<T> Slice<T>(List<T> list,object menu)
    {
        var s=S(menu);s.Layout=G(menu,"ModListLayout");s.Total=list.Count;
        s.Stride=44+Math.Max(0,I(s.Layout,"Spacing",4));
        var view=G(menu,"ModScrollView");
        int offset=G(menu,"IsRebuildingUI") is true?I(menu,"LastSidebarScrollOffset",I(view,"ScrollOffset")):I(view,"ScrollOffset");
        (s.First,s.Count)=!virtualReady||s.VirtualFailed||s.ForceFull||G(menu,"IsGamepadNavigationActive") is true?(0,list.Count):Range(list.Count,offset,ViewHeight(menu,s),s.Stride);
        windows++;rowsBuilt+=s.Count;
        return s.Count==list.Count?list:list.GetRange(s.First,s.Count);
    }
    internal static int SpacerHeight(int count,int stride,int gap)=>Math.Max(0,count*stride-gap);
    static object Spacer(int count,State s)
    {
        var p=Activator.CreateInstance(panel!)!;int gap=s.Stride-44;
        W(p,"Height",SpacerHeight(count,s.Stride,gap));W(p,"Width",216);W(p,"IsEnabled",false);
        return p;
    }
    static void SidebarBuilt(object __instance)
    {
        if(!virtualReady)return;
        var s=S(__instance);
        if(G(__instance,"ModListLayout") is not object layout||G(layout,"Children") is not IList rows)return;
        try
        {
            foreach(var row in rows)if(row!=null)
            {
                W(row,"Height",44);W(row,"MinHeight",44);
                if(G(row,"Tooltip") is not string tip||string.IsNullOrEmpty(tip))
                    if(G(row,"Text") is string label)W(row,"Tooltip",label);
            }
            if(s.First>0){var spacer=Spacer(s.First,s);V(layout,"AddChild",spacer);rows.Remove(spacer);rows.Insert(0,spacer);}
            int after=s.Total-s.First-s.Count;if(after>0)V(layout,"AddChild",Spacer(after,s));
            Dirty(layout);
        }
        catch(Exception e)
        {
            s.VirtualFailed=true;Bootstrap.Warn("Sidebar virtualization disabled: "+e.GetBaseException().Message);
            if(!s.Recycling){s.Recycling=true;try{sidebarBuild?.Invoke(__instance,null);}finally{s.Recycling=false;}}
        }
    }
    static void Recycle(object menu,State s)
    {
        if(s.Recycling||sidebarBuild==null)return;
        s.Recycling=true;
        try
        {
            var router=G(menu,"InputRouter");
            // Stock rows are replaced; clear only router targets within that list.
            foreach(string name in new[]{"HoveredElement","FocusedElement","PendingTouchTarget"})
            {
                var target=G(router,name);
                if(Descendant(target,s.Layout))
                {if(name=="FocusedElement")W(target,"IsFocused",false);W(router,name,null);}
            }
            sidebarBuild.Invoke(menu,null);Resolve(G(menu,"RootWindow"));
        }
        finally{s.Recycling=false;}
    }
    static bool Descendant(object? child,object? parent)
    {if(parent==null)return false;for(int n=0;n<64&&child!=null;n++,child=G(child,"Parent"))if(ReferenceEquals(child,parent))return true;return false;}
    static void Gamepad(object __instance)
    {
        try
        {
            var s=S(__instance);s.ForceFull=true;
            if(s.Collapsed&&s.Initialized){s.Collapsed=false;ApplyNav(__instance,s);}
            if(s.Count<s.Total)Recycle(__instance,s);
        }catch(Exception e){Bootstrap.Warn("Controller sidebar fallback: "+e.GetBaseException().Message);}
    }
    static void Rebuilt(object __instance)
    {
        if(!navReady)return;
        try
        {
            var s=S(__instance);var root=G(__instance,"RootWindow");
            if(root==null||ReferenceEquals(root,s.Root))return;
            bool first=!s.Initialized;s.TipTarget=null;s.Root=root;s.Side=G(__instance,"SidebarPanelContainer");s.Main=G(__instance,"MainPanelContainer");
            s.SideLayout=FirstChild(s.Side);s.MainLayout=FirstChild(s.Main);s.Scroll=G(__instance,"ModScrollView");s.SettingsScroll=G(__instance,"SettingsScrollView");
            if(s.SideLayout==null||s.MainLayout==null||s.Scroll==null||s.SettingsScroll==null)return;
            s.MainWidth=I(s.Main,"Width");s.MainX=I(G(s.Main,"LocalOffset"),"X");s.MainLayoutWidth=I(s.MainLayout,"Width");s.SettingsWidth=I(s.SettingsScroll,"Width");
            s.SideHeight=I(s.SideLayout,"Height");s.SideScrollHeight=I(s.Scroll,"Height");
            if(s.MainWidth<=0||s.SideHeight<180)return;
            if(first||!s.UserNavChoice)s.Collapsed=I(__instance,"width")<900||I(G(game,"uiViewport"),"Width",I(__instance,"width"))/Math.Max(.1,Bootstrap.Num(G(menuType,"ActiveScale"),1))<900;
            var ctor=button!.GetConstructors(All).Single(c=>c.GetParameters().Length==3&&c.GetParameters()[0].ParameterType==typeof(string)&&c.GetParameters()[1].ParameterType==typeof(Action));
            s.Toggle=ctor.Invoke(new object?[]{"Mods",(Action)(()=>Toggle(__instance)),null});
            W(s.Toggle,"Height",44);W(s.Toggle,"Width",52);V(s.Side,"AddChild",s.Toggle);
            s.Initialized=true;s.ImeRoot=root;s.BaseOffset=G(root,"LocalOffset");s.Shift=0;
            ApplyNav(__instance,s);
        }catch(Exception e){Bootstrap.Warn("Responsive navigation: "+e.GetBaseException().Message);}
    }
    static void Toggle(object menu)
    {
        var s=S(menu);
        if(G(menu,"ActiveModal")!=null||G(menu,"ActiveDropdownOverlay")!=null)return;
        s.UserNavChoice=true;s.Collapsed=!s.Collapsed;ApplyNav(menu,s);navChanges++;
    }
    static void ApplyNav(object menu,State s)
    {
        if(s.Toggle==null)return;
        const int wide=260,strip=50;
        bool right=G(G(menu,"Config"),"SidebarOnRight") is true;
        var geometry=NavGeometry(s.MainWidth,s.Collapsed,right);
        int reclaimed=wide-geometry.Side;
        W(s.Side,"Width",geometry.Side);Offset(s.Side,right?I(menu,"width")-geometry.Side:0,0);
        Visible(s.SideLayout,!s.Collapsed);
        W(s.SideLayout,"Height",Math.Max(1,s.SideHeight-strip));Offset(s.SideLayout,0,strip);
        W(s.Scroll,"Height",Math.Max(72,s.SideScrollHeight-strip));
        Offset(s.Toggle,8,3);W(s.Toggle,"Width",s.Collapsed?52:244);W(s.Toggle,"Text",s.Collapsed?"Mods":"Hide mods");
        Offset(s.Main,geometry.MainX,0);W(s.Main,"Width",geometry.Main);
        W(s.MainLayout,"Width",s.MainLayoutWidth+reclaimed);W(s.SettingsScroll,"Width",s.SettingsWidth+reclaimed);
        foreach(var o in new[]{s.Side,s.SideLayout,s.Scroll,s.Main,s.MainLayout,s.SettingsScroll,s.Toggle})Dirty(o);
        Resolve(s.Root);
    }
    internal static void Update(object menu,bool touchDown,bool touchWaiting,object? keyboardBox)
    {
        try
        {
            var s=S(menu);
            if(virtualReady&&!s.VirtualFailed&&!s.Collapsed&&s.Total>0&&s.Layout!=null&&!s.Recycling)
            {
                bool gamepad=G(menu,"IsGamepadNavigationActive") is true;
                if(!gamepad&&!touchWaiting)s.ForceFull=false;
                var view=G(menu,"ModScrollView");int offset=I(view,"ScrollOffset"),height=I(view,"Height",480);
                var desired=Range(s.Total,offset,height,s.Stride);
                int visibleFirst=Math.Max(0,offset/s.Stride),visibleLast=visibleFirst+(int)Math.Ceiling(height/(double)s.Stride)+1;
                bool needs=s.ForceFull||gamepad?s.Count!=s.Total:
                    s.Count==s.Total&&desired.Count<s.Total||visibleFirst<s.First||visibleLast>s.First+s.Count&&s.First+s.Count<s.Total;
                // Keep a pending tap target stable. A real drag has already canceled the stock click.
                if(needs&&!touchWaiting&&(!touchDown||G(view,"IsTouchDragging") is true))Recycle(menu,s);
            }
            Insets(menu,s,keyboardBox);
        }
        catch(Exception e){Bootstrap.Warn("Mobile UI update: "+e.GetBaseException().Message);}
    }
    internal static object? TouchTarget(object menu,int x,int y,double scale)
    {
        if(hitTest==null||G(menu,"ActiveModal")!=null||G(menu,"ActiveDropdownOverlay")!=null)return null;
        try
        {
            var root=G(menu,"RootWindow");var p=Point(root,(int)(x/scale),(int)(y/scale));
            var target=hitTest.Invoke(G(menu,"InputRouter"),new[]{root,p});
            for(var c=target;c!=null;c=G(c,"Parent"))
            {
                if(c.GetType().Name is "SliderControl" or "TextboxControl" or "KeybindControl" or "DropdownControl")return null;
                if(G(c,"OnRightClick") is Delegate||G(c,"Tooltip") is string t&&!string.IsNullOrWhiteSpace(t))return c;
            }
        }catch(Exception e){Bootstrap.Warn("Long press hit test: "+e.GetBaseException().Message);}
        return null;
    }
    internal static bool LongPress(object menu,object target,int x,int y,double scale)
    {
        if(!ReferenceEquals(target,TouchTarget(menu,x,y,scale)))return false;
        if(G(target,"OnRightClick") is Delegate d)
        {var p=Point(target,(int)(x/scale),(int)(y/scale));d.DynamicInvoke(p);longPresses++;return true;}
        if(G(target,"Tooltip") is string t&&!string.IsNullOrWhiteSpace(t))
        {var s=S(menu);s.TipTarget=target;s.TipUntil=Stopwatch.GetTimestamp()+2*Stopwatch.Frequency;W(G(menu,"InputRouter"),"HoveredElement",target);longPresses++;return true;}
        return false;
    }
    static bool PinnedTooltip(object __instance,object __0,ref string? __result)
    {
        var s=S(__instance);
        if(s.TipTarget==null)return true;
        if(Stopwatch.GetTimestamp()>s.TipUntil||G(__instance,"ActiveModal")!=null||G(__instance,"ActiveDropdownOverlay")!=null)
        {s.TipTarget=null;return true;}
        if(!Descendant(s.TipTarget,__0)||!IsAttached(s.TipTarget,__0))return true;
        var text=G(s.TipTarget,"Tooltip") as string;if(string.IsNullOrWhiteSpace(text))return true;
        __result=text;return false;
    }
    static bool IsAttached(object? child,object root)
    {
        while(child!=null&&!ReferenceEquals(child,root))
        {
            if(I(child,"Visibility")!=0)return false;
            var parent=G(child,"Parent");
            if(G(parent,"Children") is not IList children||!children.Contains(child))return false;
            child=parent;
        }
        return ReferenceEquals(child,root);
    }
    internal static void CancelTip(object? menu){if(menu!=null&&states.TryGetValue(menu,out var s))s.TipTarget=null;}
    internal static int Gesture(double elapsed,int dx,int dy,double scale,bool ended)
    {if(Math.Max(Math.Abs(dx),Math.Abs(dy))>12*Math.Max(.1,scale))return 1;if(elapsed>=550)return 2;return ended?1:0;}
    static Type? Find(string n)=>AppDomain.CurrentDomain.GetAssemblies().Select(a=>a.GetType(n,false)).FirstOrDefault(t=>t!=null);
    static int RawViewport()=>I(G(G(G(game,"graphics"),"GraphicsDevice"),"Viewport"),"Height");
    // Android Java/Xamarin bridge is optional; only query a live Activity, never launch one.
    static int NativeImeHeight()
    {
        foreach(var name in new[]{"Microsoft.Xna.Framework.Game","Microsoft.Xna.Framework.AndroidGameActivity","Microsoft.Maui.ApplicationModel.Platform","Xamarin.Essentials.Platform"})
        {
            try
            {
                var t=Find(name);if(t==null)continue;
                var activity=G(t,"Activity")??G(t,"CurrentActivity")??G(t,"Instance");
                var decor=G(G(activity,"Window"),"DecorView");if(decor==null)continue;
                var insets=G(decor,"RootWindowInsets");var type=Find("Android.Views.WindowInsets+Type");
                var mask=V(type,"Ime");if(mask!=null&&V(insets,"IsVisible",mask) is true)
                    return I(V(insets,"GetInsets",mask),"Bottom");
                var rectType=Find("Android.Graphics.Rect");
                if(rectType!=null&&Activator.CreateInstance(rectType) is object rect)
                {V(decor,"GetWindowVisibleDisplayFrame",rect);int h=I(decor,"Height");int bottom=I(rect,"Bottom");if(h>0&&bottom>0&&h-bottom>h/5)return h-bottom;}
            }catch{/* unsupported platform member: try next activity ABI */}
        }
        return 0;
    }
    internal static int KeyboardShift(int viewport,int before,int ime,double scale,int bottom)
    {
        if(viewport<=0||before<=0||scale<=0)return 0;
        int resized=Math.Max(0,before-viewport);
        int obstruction=Math.Max(0,ime-resized);
        if(obstruction==0&&resized<before/8)return 0;
        int safe=(int)((viewport-obstruction)/scale)-16;
        return Math.Clamp(bottom-safe,0,Math.Max(0,bottom-48));
    }
    static object? FindBox(object? root,object target,int depth=0)
    {
        if(root==null||depth>32)return null;if(ReferenceEquals(G(root,"InnerTextBox"),target))return root;
        if(G(root,"Children") is IList rows)foreach(var row in rows)if(FindBox(row,target,depth+1) is object found)return found;
        return null;
    }
    static void Insets(object menu,State s,object? box)
    {
        var root=G(menu,"RootWindow");if(root==null)return;int vp=RawViewport();
        if(!ReferenceEquals(root,s.ImeRoot)){s.ImeRoot=root;s.BaseOffset=G(root,"LocalOffset");s.Shift=0;}
        if(box==null)
        {
            if(s.Shift!=0&&s.BaseOffset!=null){W(root,"LocalOffset",s.BaseOffset);s.Shift=0;Resolve(root);imeChanges++;}
            if(vp>0)s.ViewportBefore=vp;return;
        }
        if(s.BaseOffset==null)s.BaseOffset=G(root,"LocalOffset");
        var field=FindBox(root,box);if(field==null||s.BaseOffset==null)return;
        double scale=Bootstrap.Num(G(menuType,"ActiveScale"),1)*Bootstrap.Num(G(G(game,"options"),"uiScale"),1);
        if(!double.IsFinite(scale)||scale<.1)return;
        var b=G(field,"Bounds");int bottom=I(b,"Y")+I(b,"Height")+s.Shift;
        int before=s.ViewportBefore>0?s.ViewportBefore:vp;
        int shift=KeyboardShift(vp,before,NativeImeHeight(),scale,bottom);
        if(shift==s.Shift)return;
        Offset(root,I(s.BaseOffset,"X"),I(s.BaseOffset,"Y")-shift);s.Shift=shift;Resolve(root);imeChanges++;
    }
    internal static bool OverBudget(int pages,long bytes)=>pages>2||bytes>16L*1024*1024;
    internal static void ReleaseAtlases(Action invalidate,Action[] reset,IDisposable[] textures)
    {
        invalidate();
        foreach(var action in reset)action();
        foreach(var t in textures){long size=4L*I(t,"Width")*I(t,"Height");t.Dispose();atlasPages++;atlasBytes+=size;}
    }
    internal static (int Side,int Main,int MainX) NavGeometry(int originalMain,bool collapsed,bool right)
    {int side=collapsed?68:260;return(side,originalMain+260-side,right?0:side);}
    internal static void Closed(){idle=0;evictionPending=true;}
    internal static void Idle(bool menuOpen,bool drawing)
    {
        if(menuOpen||drawing){idle=0;return;}
        if(!fontsReady||!evictionPending||++idle!=90)return;
        evictionPending=false;
        try
        {
            var systems=new[]{"RegularFontSystem","MediumFontSystem","VanillaRegularFontSystem","VanillaMediumFontSystem"}
                .Select(n=>G(fontManager,n)).Where(v=>v!=null).Distinct(ReferenceEqualityComparer.Instance).ToArray();
            var all=new List<(object System,List<IDisposable> Textures)>();
            foreach(var system in systems)
            {
                if(system==null||system.GetType().FullName!="FontStashSharp.FontSystem"||system.GetType().Assembly.ManifestModule.ModuleVersionId!=FontMvid||G(system,"ExistingTexture")!=null||
                   G(system,"Atlases") is not IEnumerable atlases||Method(system.GetType(),"Reset",0)==null)continue;
                var textures=new List<IDisposable>();
                foreach(var atlas in atlases)if(G(atlas,"Texture") is IDisposable t)textures.Add(t);
                if(textures.Count>0)all.Add((system,textures));
            }
            var external=new HashSet<object>(ReferenceEqualityComparer.Instance);
            foreach(var system in systems)if(G(system,"ExistingTexture") is object t)external.Add(t);
            var unique=all.SelectMany(a=>a.Textures).Distinct(ReferenceEqualityComparer.Instance).OfType<IDisposable>().Where(t=>!external.Contains(t)).ToArray();
            long bytes=unique.Sum(t=>4L*I(t,"Width")*I(t,"Height"));
            if(!OverBudget(unique.Length,bytes))return;
            // Only dispose after all owners have successfully detached their atlases.
            ReleaseAtlases(()=>V(fontManager,"InvalidateFontCache"),
                all.Select(item=>(Action)(()=>Method(item.System.GetType(),"Reset",0)!.Invoke(item.System,null))).ToArray(),unique);
        }catch(Exception e){Bootstrap.Warn("Owned font atlas eviction: "+e.GetBaseException().Message);}
    }
    internal static void Status()=>Bootstrap.Log($"Sidebar virtualization={virtualReady}, windows={windows}, constructed rows={rowsBuilt}; responsive navigation={navReady}, toggles={navChanges}; keyboard inset changes={imeChanges}; long presses={longPresses}; evicted atlas pages={atlasPages}, bytes={atlasBytes}.");
}
