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
    static int windows,rowsBuilt,navChanges,imeChanges,longPresses,atlasPages,snapshotBuilds,snapshotHits,padMoves;
    static long atlasBytes;
    static int idle,imeSamples;
    static string imeSource="none";
    static bool evictionPending;
    static readonly ConditionalWeakTable<object,State> states=new();
    sealed class State
    {
        public object? Layout,Root,Toggle,Main,Side,SideLayout,MainLayout,Scroll,SettingsScroll;
        public int Total,First,Count,Stride=48,MainWidth,MainX,MainLayoutWidth,SettingsWidth,SideHeight,SideScrollHeight;
        public bool Collapsed,Initialized,Recycling,VirtualFailed,UserNavChoice,Snapping;
        public object? Snapshot,SnapshotMods,SnapshotLayout;
        public int SnapshotModCount;
        public string? SnapshotQuery,SnapshotCategory;
        public bool SnapshotSearch;
        public object? SnapshotSort;
        public readonly Dictionary<int,int> PositionByTag=new();
        public int[] Tags=Array.Empty<int>();
        public object? BaseOffset,ImeRoot,TipTarget;
        public long TipUntil;
        public int Shift,ViewportBefore;
        public string? ImeSource;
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
        if(virtualReady&&OrderingCache.Bind(Method(a.GetType(N+"Utilities.FuzzyMatcher"),"FuzzyMatch",3))&&
            Patch(h,sidebarBuild,trans:nameof(OrderingIL)))installed.Add("MCM-PERF02: bounded exact fuzzy and sort memoization");
        navReady=button!=null&&Patch(h,Method(menuType,"RebuildUI",0),post:nameof(Rebuilt));
        Patch(h,Method(menuType,"NavigateGamepadSpatial",2),pre:nameof(Gamepad));
        Patch(h,Method(menuType,"SnapCursorToElement",2),pre:nameof(Snap));
        PlatformIme.Configure(game);
        fontsReady=fontManager!=null&&Method(fontManager,"InvalidateFontCache",0)!=null;
        if(virtualReady)installed.Add("MCM-PERF02: cached filtered ordering, bounded touch/controller row construction");
        if(navReady)installed.Add("MCM-CB05: responsive collapsible navigation");
        if(hitTest!=null)installed.Add("MCM-CB: dedicated long press");
        installed.Add("MCM-CB: Android UI-thread window insets, viewport and safe-area fallback");
        if(fontsReady)installed.Add("MCM-PERF06: idle owned font atlas eviction");
    }
    // Exact filtered List<(int,RegisteredMod,int)> enumeration, after stock sorting.
    static int Local(CodeInstruction c)
    {
        if(c.operand is LocalBuilder lb)return lb.LocalIndex;
        if(c.operand is int i)return i;
        if(c.operand is byte b)return b;
        if(c.operand is sbyte sb)return sb;
        return -1;
    }
    // The audited method initializes its sorted list in local 4, after computing
    // the query/card-style locals used by row rendering. On scroll-only recycling
    // use the previously published exact list and jump over filtering/sorting.
    static IEnumerable<CodeInstruction> SliceIL(IEnumerable<CodeInstruction> source,ILGenerator generator)
    {
        var codes=source.ToList();
        var matches=codes.Where(c=>c.operand is MethodInfo m&&m.Name=="GetEnumerator"&&m.DeclaringType is Type t&&t.IsGenericType&&t.GetGenericTypeDefinition()==typeof(List<>)&&
            t.GetGenericArguments()[0] is Type item&&item.IsGenericType&&item.GetGenericTypeDefinition()==typeof(ValueTuple<,,>)&&item.GetGenericArguments()[0]==typeof(int)&&item.GetGenericArguments()[1].FullName==N+"Models.RegisteredMod"&&item.GetGenericArguments()[2]==typeof(int)).ToArray();
        if(matches.Length!=1)throw new InvalidOperationException("Expected one exact sorted sidebar enumerator");
        var match=matches[0];var listType=((MethodInfo)match.operand).DeclaringType!;
        var type=listType.GetGenericArguments()[0];int end=codes.IndexOf(match);
        if(end<1||Local(codes[end-1])!=4||(codes[end-1].opcode!=OpCodes.Ldloc&&codes[end-1].opcode!=OpCodes.Ldloc_S))
            throw new InvalidOperationException("Sorted sidebar list local changed");
        var stores=codes.Select((c,i)=>(c,i)).Where(v=>v.i>0&&v.i<end&&(v.c.opcode==OpCodes.Stloc||v.c.opcode==OpCodes.Stloc_S)&&Local(v.c)==4&&codes[v.i-1].opcode==OpCodes.Newobj&&codes[v.i-1].operand is ConstructorInfo ctor&&ctor.DeclaringType==listType&&ctor.GetParameters().Length==0).ToArray();
        if(stores.Length!=1||match.blocks.Count!=0||codes[end-1].blocks.Count!=0||stores[0].c.blocks.Count!=0)
            throw new InvalidOperationException("Sidebar cache branch shape changed");
        var target=generator.DefineLabel();codes[end-1].labels.Add(target);
        var miss=generator.DefineLabel();var pop=new CodeInstruction(OpCodes.Pop);pop.labels.Add(miss);
        var store=stores[0].c;
        codes.InsertRange(stores[0].i+1,new[]{new CodeInstruction(OpCodes.Ldarg_0),
            new CodeInstruction(OpCodes.Call,typeof(MobileUI).GetMethod(nameof(Cached),All)!.MakeGenericMethod(type)),
            new CodeInstruction(OpCodes.Dup),new CodeInstruction(OpCodes.Brfalse,miss),
            new CodeInstruction(store.opcode,store.operand),new CodeInstruction(OpCodes.Br,target),pop});
        var load=new CodeInstruction(OpCodes.Ldarg_0);load.labels.AddRange(match.labels);match.labels.Clear();
        codes.InsertRange(codes.IndexOf(match),new[]{load,new CodeInstruction(OpCodes.Call,typeof(MobileUI).GetMethod(nameof(Slice),All)!.MakeGenericMethod(type))});
        return codes;
    }
    static IEnumerable<CodeInstruction> OrderingIL(IEnumerable<CodeInstruction> source)
    {
        var codes=source.ToList();
        var fuzzy=codes.Where(c=>c.operand is MethodInfo m&&m.DeclaringType?.FullName==N+"Utilities.FuzzyMatcher"&&m.Name=="FuzzyMatch"&&m.ReturnType==typeof(bool)&&
            m.GetParameters().Select(p=>p.ParameterType).SequenceEqual(new[]{typeof(ReadOnlySpan<char>),typeof(ReadOnlySpan<char>),typeof(int).MakeByRefType()})).ToArray();
        var sorts=codes.Where(c=>c.operand is MethodInfo m&&m.Name=="Sort"&&m.DeclaringType is Type t&&t.IsGenericType&&t.GetGenericTypeDefinition()==typeof(List<>)&&
            t.GetGenericArguments()[0] is Type item&&item.IsGenericType&&item.GetGenericTypeDefinition()==typeof(ValueTuple<,,>)&&item.GetGenericArguments()[1].FullName==N+"Models.RegisteredMod"&&m.GetParameters().Length==1&&
            m.GetParameters()[0].ParameterType==typeof(Comparison<>).MakeGenericType(item)).ToArray();
        if(fuzzy.Length!=3||sorts.Length!=3||sorts.Any(c=>c.blocks.Count!=0))
            throw new InvalidOperationException("Exact sidebar fuzzy/sort call sites changed");
        foreach(var c in fuzzy){c.opcode=OpCodes.Call;c.operand=typeof(OrderingCache).GetMethod(nameof(OrderingCache.Match),All)!;}
        for(int n=0;n<sorts.Length;n++)
        {
            var c=sorts[n];var type=((MethodInfo)c.operand).DeclaringType!.GetGenericArguments()[0];
            var load=new CodeInstruction(OpCodes.Ldarg_0);load.labels.AddRange(c.labels);c.labels.Clear();
            codes.InsertRange(codes.IndexOf(c),new[]{load,new CodeInstruction(OpCodes.Ldc_I4,n)});
            c.opcode=OpCodes.Call;c.operand=typeof(OrderingCache).GetMethod(nameof(OrderingCache.Sort),All)!.MakeGenericMethod(type);
        }
        return codes;
    }
    static bool SnapshotMatches(object menu,State s)
    {
        var mods=G(menu,"Mods");
        return ReferenceEquals(s.SnapshotLayout,G(menu,"ModListLayout"))&&ReferenceEquals(s.SnapshotMods,mods)&&
            s.SnapshotModCount==I(mods,"Count")&&s.SnapshotSearch==(G(menu,"IsSearchActive") is true)&&
            s.SnapshotQuery==(G(menu,"SearchQuery") as string)&&s.SnapshotCategory==(G(menu,"SelectedCategory") as string)&&
            Equals(s.SnapshotSort,G(G(menu,"Config"),"ModSortOrder"));
    }
    static List<T>? Cached<T>(object menu)
    {
        var s=S(menu);
        if(!s.Recycling||s.VirtualFailed||!SnapshotMatches(menu,s)||s.Snapshot is not List<T> list)return null;
        snapshotHits++;return list;
    }
    static void PublishSnapshot<T>(List<T> list,object menu,State s)
    {
        if(ReferenceEquals(list,s.Snapshot))return;
        s.Snapshot=list;s.SnapshotLayout=G(menu,"ModListLayout");s.SnapshotMods=G(menu,"Mods");s.SnapshotModCount=I(s.SnapshotMods,"Count");
        s.SnapshotQuery=G(menu,"SearchQuery") as string;s.SnapshotCategory=G(menu,"SelectedCategory") as string;
        s.SnapshotSearch=G(menu,"IsSearchActive") is true;s.SnapshotSort=G(G(menu,"Config"),"ModSortOrder");
        s.PositionByTag.Clear();s.Tags=new int[list.Count];
        for(int i=0;i<list.Count;i++)
        {
            if(list[i] is not ITuple tuple||tuple[0] is not int tag)throw new InvalidOperationException("Sidebar item identity missing");
            s.Tags[i]=tag;s.PositionByTag.Add(tag,i);
        }
        snapshotBuilds++;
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
        var s=S(menu);s.Layout=G(menu,"ModListLayout");s.Total=list.Count;PublishSnapshot(list,menu,s);
        s.Stride=44+Math.Max(0,I(s.Layout,"Spacing",4));
        var view=G(menu,"ModScrollView");
        int offset=G(menu,"IsRebuildingUI") is true?I(menu,"LastSidebarScrollOffset",I(view,"ScrollOffset")):I(view,"ScrollOffset");
        (s.First,s.Count)=!virtualReady||s.VirtualFailed?(0,list.Count):Range(list.Count,offset,ViewHeight(menu,s),s.Stride);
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
            var oldSelected=G(menu,"GamepadSelectedElement");
            int? tag=Descendant(oldSelected,s.Layout)&&G(oldSelected,"Tag") is int n?n:null;
            // Stock rows are replaced; clear only router targets within that list.
            foreach(string name in new[]{"HoveredElement","FocusedElement","PendingTouchTarget"})
            {
                var target=G(router,name);
                if(Descendant(target,s.Layout))
                {if(name=="FocusedElement")W(target,"IsFocused",false);W(router,name,null);}
            }
            sidebarBuild.Invoke(menu,null);Resolve(G(menu,"RootWindow"));
            if(tag.HasValue)
            {
                var replacement=Row(s,tag.Value);
                W(menu,"GamepadSelectedElement",replacement);
                if(replacement!=null&&G(menu,"IsGamepadNavigationActive") is true)V(router,"SetGamepadHoverTarget",replacement);
            }
        }
        finally{s.Recycling=false;}
    }
    static bool Descendant(object? child,object? parent)
    {if(parent==null)return false;for(int n=0;n<64&&child!=null;n++,child=G(child,"Parent"))if(ReferenceEquals(child,parent))return true;return false;}
    static object? Row(State s,int tag)
    {
        if(G(s.Layout,"Children") is not IList rows)return null;
        foreach(var row in rows)if(G(row,"Tag") is int n&&n==tag)return row;
        return null;
    }
    internal static int NextPosition(int current,int direction,int total)
    {if(current<0||current>=total||direction==0)return -1;int next=current+Math.Sign(direction);return next>=0&&next<total?next:-1;}
    internal static int RevealOffset(int position,int stride,int height,int current,int maximum)
    {
        int top=position*stride+2,bottom=top+44;int target=current;
        if(top<current+12)target=top-12;
        else if(bottom>current+height-12)target=bottom-height+12;
        return Math.Clamp(target,0,Math.Max(0,maximum));
    }
    static bool FocusAt(object menu,State s,int position,bool sound)
    {
        if(position<0||position>=s.Tags.Length||G(menu,"ModScrollView") is not object view)return false;
        int tag=s.Tags[position];
        int offset=I(view,"ScrollOffset"),height=I(view,"Height",480);
        int target=RevealOffset(position,s.Stride,height,offset,I(view,"MaxScrollOffset"));
        if(target!=offset){W(view,"ScrollOffset",target);Resolve(G(menu,"RootWindow"));}
        if(position<s.First||position>=s.First+s.Count)Recycle(menu,s);
        object? row=Row(s,tag);if(row==null)return false;
        s.Snapping=true;
        try{V(menu,"SnapCursorToElement",row,sound);padMoves++;return true;}
        finally{s.Snapping=false;}
    }
    static bool Gamepad(object __instance,int __0,int __1,ref bool __result)
    {
        if(!virtualReady||G(__instance,"ActiveModal")!=null||G(__instance,"ActiveDropdownOverlay")!=null)return true;
        try
        {
            var s=S(__instance);if(s.VirtualFailed)return true;
            if(s.Collapsed&&s.Initialized){s.Collapsed=false;ApplyNav(__instance,s);}
            var selected=G(__instance,"GamepadSelectedElement");
            // Vertical movement in the sidebar follows sorted logical positions, not
            // the currently allocated buttons. All other spatial/control paths stay stock.
            if(__0==0&&__1!=0&&Descendant(selected,s.Layout)&&G(selected,"Tag") is int tag&&s.PositionByTag.TryGetValue(tag,out int current))
            {
                int next=NextPosition(current,__1,s.Total);
                if(next>=0&&FocusAt(__instance,s,next,true)){__result=true;return false;}
            }
        }catch(Exception e){Bootstrap.Warn("Virtual controller navigation: "+e.GetBaseException().Message);}
        return true;
    }
    static bool Snap(object __instance,object __0,bool __1)
    {
        // Stock spatial movement from the settings area may select a visible fallback
        // row when the selected mod is far outside the viewport. Restore the logical
        // selected mod only when stock has actually chosen to enter the sidebar.
        if(!virtualReady||G(__instance,"ActiveModal")!=null||G(__instance,"ActiveDropdownOverlay")!=null)return true;
        try
        {
            var s=S(__instance);if(s.Snapping||s.VirtualFailed)return true;
            var prior=G(__instance,"GamepadSelectedElement");
            if(Descendant(prior,s.Main)&&Descendant(__0,s.Layout)&&G(__0,"Tag") is int candidate&&
                G(__instance,"SelectedIndex") is int selected&&selected!=candidate&&s.PositionByTag.TryGetValue(selected,out int pos))
                return !FocusAt(__instance,s,pos,__1);
        }catch(Exception e){Bootstrap.Warn("Virtual controller snap: "+e.GetBaseException().Message);}
        return true;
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
                var view=G(menu,"ModScrollView");int offset=I(view,"ScrollOffset"),height=I(view,"Height",480);
                var desired=Range(s.Total,offset,height,s.Stride);
                int visibleFirst=Math.Max(0,offset/s.Stride),visibleLast=visibleFirst+(int)Math.Ceiling(height/(double)s.Stride)+1;
                bool needs=s.Count==s.Total&&desired.Count<s.Total||visibleFirst<s.First||visibleLast>s.First+s.Count&&s.First+s.Count<s.Total;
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
    static object? RawViewport()=>G(G(G(game,"graphics"),"GraphicsDevice"),"Viewport");
    internal static int KeyboardShift(int viewport,int before,int ime,double scale,int bottom)
    {
        if(viewport<=0||before<=0||scale<=0)return 0;
        int safe=ime>0?viewport-Math.Max(0,ime-Math.Max(0,before-viewport)):viewport;
        return ShiftAbove(safe,scale,bottom);
    }
    internal static int ShiftAbove(int safeRaw,double scale,int bottom)
    {
        if(safeRaw<=0||scale<=0||!double.IsFinite(scale))return Math.Max(0,bottom-48);
        int safe=(int)(safeRaw/scale)-16;
        return Math.Clamp(bottom-safe,0,Math.Max(0,bottom-48));
    }
    internal static void KeyboardOpening(object? menu)
    {
        PlatformIme.Begin();
        if(menu!=null){var s=S(menu);s.ViewportBefore=I(RawViewport(),"Height",s.ViewportBefore);}
    }
    internal static void KeyboardClosed()=>PlatformIme.End();
    static object? FindBox(object? root,object target,int depth=0)
    {
        if(root==null||depth>32)return null;if(ReferenceEquals(G(root,"InnerTextBox"),target))return root;
        if(G(root,"Children") is IList rows)foreach(var row in rows)if(FindBox(row,target,depth+1) is object found)return found;
        return null;
    }
    static void Insets(object menu,State s,object? box)
    {
        var root=G(menu,"RootWindow");if(root==null)return;var viewport=RawViewport();int vp=I(viewport,"Height");
        if(!ReferenceEquals(root,s.ImeRoot)){s.ImeRoot=root;s.BaseOffset=G(root,"LocalOffset");s.Shift=0;}
        if(box==null)
        {
            s.ImeSource=null;
            if(s.Shift!=0&&s.BaseOffset!=null){W(root,"LocalOffset",s.BaseOffset);s.Shift=0;Resolve(root);imeChanges++;}
            if(vp>0)s.ViewportBefore=vp;return;
        }
        if(s.BaseOffset==null)s.BaseOffset=G(root,"LocalOffset");
        var field=FindBox(root,box);if(field==null||s.BaseOffset==null)return;
        double scale=Bootstrap.Num(G(menuType,"ActiveScale"),1)*Bootstrap.Num(G(G(game,"options"),"uiScale"),1);
        if(!double.IsFinite(scale)||scale<.1)return;
        var b=G(field,"Bounds");int bottom=I(b,"Y")+I(b,"Height")+s.Shift;
        int before=s.ViewportBefore>0?s.ViewportBefore:vp;
        var sample=PlatformIme.Poll();
        var safe=PlatformIme.SafeHeight(vp,before,I(viewport,"Width",vp),sample?.Bottom??0,sample?.DisplayHeight??0);
        if(s.ImeSource!=safe.Source){s.ImeSource=safe.Source;imeSource=safe.Source;imeSamples++;}
        int shift=ShiftAbove(safe.Safe,scale,bottom);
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
    internal static void Status(){OrderingCache.Status();Bootstrap.Log($"Sidebar virtualization={virtualReady}, windows={windows}, constructed rows={rowsBuilt}, ordered builds={snapshotBuilds}, cache hits={snapshotHits}, controller moves={padMoves}; responsive navigation={navReady}, toggles={navChanges}; keyboard inset changes={imeChanges}, source={imeSource}, source changes={imeSamples}; long presses={longPresses}; evicted atlas pages={atlasPages}, bytes={atlasBytes}.");}
}
