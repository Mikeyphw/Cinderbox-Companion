using System.Collections;
using System.Diagnostics;
using System.Reflection;
using System.Reflection.Emit;
using System.Runtime.CompilerServices;
using HarmonyLib;

namespace McmCinderboxCompat;

internal static class Performance
{
    const BindingFlags All=BindingFlags.Public|BindingFlags.NonPublic|BindingFlags.Instance|BindingFlags.Static;
    const string N="ModernConfigMenu.Framework.";
    static Assembly? assembly;
    static Type? fontManager, menuType;
    static readonly ConditionalWeakTable<byte[],PathRecord> deferredBytes=new();
    static readonly ConditionalWeakTable<object,FontQueue> queues=new();
    static readonly ConditionalWeakTable<object,LayoutRecord> layoutRecords=new();
    static readonly List<WeakReference<object>> fontObjects=new();
    static readonly Dictionary<string,(long Count,long Total,long Max)> counters=new();
    static readonly Dictionary<(Type,string),MemberInfo?> memberCache=new();
    static readonly object gate=new();
    static int tick, fontLoaded, fontDeferred, cacheTrim, layoutSkipped, staleSearchSkipped;
    static bool deferFonts, firstMenu=true, busySearch, enabled;
    static string? queuedQuery;
    static WeakReference<object>? searchOwner;
    static object? currentMenu;
    static int layoutEpoch, drawDepth;
    static object? sampler;
    static readonly ConditionalWeakTable<object,SearchState> searches=new();
    static readonly ConditionalWeakTable<object,TouchLayout> touchLayouts=new();
    sealed class PathRecord(string path){public string Path=path;}
    sealed class FontQueue{public readonly List<string> Paths=new();public bool Loading;}
    sealed class LayoutRecord{public string? Key;public int Epoch;}
    sealed class SearchState{public string? Running,Pending;public bool Stale;}
    sealed class TouchLayout{public bool Applied;}

    internal static void Install(Assembly a,Harmony h,List<string> installed)
    {
        assembly=a;fontManager=a.GetType(N+"UI.FontManager");menuType=a.GetType(N+"UI.ModernConfigMenuUI");enabled=true;
        var fontSystem=fontManager?.GetField("RegularFontSystem",All)?.FieldType??AppDomain.CurrentDomain.GetAssemblies().Select(x=>x.GetType("FontStashSharp.FontSystem",false)).FirstOrDefault(x=>x!=null);
        // MCM-only lazy reads; a FontSystem is observed by the global prefix only if it belongs to our weak queue.
        if(fontSystem!=null)
        {
            var getters=fontSystem.GetMethods(All).Where(m=>m.Name=="GetFont"&&!m.IsStatic&&m.GetParameters().Length==1).ToArray();
            var add=fontSystem.GetMethod("AddFont",All,null,new[]{typeof(byte[])},null);
            if(getters.Length>0&&add?.ReturnType==typeof(void))
            {
                bool attached=true;
                foreach(var g in getters)attached &= Patch(h,g,pre:nameof(LoadFonts));
                if(attached)
                {
                    deferFonts=true;
                    if(!Patch(h,Method(fontManager,"Initialize",1),trans:nameof(FontInitTranspiler)))deferFonts=false;
                    else installed.Add("MCM-PERF01/06: deferred font systems + bounded text caches");
                }
            }
        }
        Patch(h,Method(fontManager,"InvalidateFontCache",0),post:nameof(Invalidate));
        // Existing UIElement.Update already culls children. Only skip redundant layout for
        // clean, unchanged ScrollView/Window instances during the same layout epoch.
        foreach(var t in new[]{N+"Containers.ScrollView",N+"Core.Window"})
            Patch(h,Method(a.GetType(t),"ResolveLayout",1),pre:nameof(LayoutPrefix),post:nameof(LayoutPostfix));
        installed.Add("MCM-PERF03/04: clean-layout coalescing");
        // Draw-local sampler memoization, not unsafe removal of scissor/render state changes.
        Patch(h,Method(menuType,"draw",1),pre:nameof(BeginDraw),post:nameof(EndDraw),final:nameof(DrawFault));
        var samplerGetter=Method(menuType,"get_ActiveSamplerState",0);
        if(samplerGetter!=null && !samplerGetter.ReturnType.IsValueType)
        {
            // generic ref result exactly matches the runtime's sampler type.
            var p=typeof(Performance).GetMethod(nameof(SamplerPrefix),All)!.MakeGenericMethod(samplerGetter.ReturnType);
            var q=typeof(Performance).GetMethod(nameof(SamplerPostfix),All)!.MakeGenericMethod(samplerGetter.ReturnType);
            try {h.Patch(samplerGetter,new HarmonyMethod(p),new HarmonyMethod(q));installed.Add("MCM-PERF05: draw-local state reuse");}catch(Exception e){Bootstrap.Warn("Sampler memoization unavailable: "+e.GetBaseException().Message);}
        }
        // Search scheduling already runs on Task.Run. Coalesce requests while the stock task owns its result slot.
        Patch(h,Method(menuType,"TriggerAsyncSearch",1),pre:nameof(SearchPrefix));
        Patch(h,Method(menuType,"MarkSearchIndexDirty",0),post:nameof(SearchInvalidated));
        Patch(h,Method(menuType,"update",1),trans:nameof(SearchCompletionTranspiler));
        installed.Add("MCM-PERF08: latest-query search coalescing");
        foreach(var (t,n,argc) in new[]{
            (N+"UI.ModernConfigMenuUI","BuildSidebarModList",0),(N+"UI.ModernConfigMenuUI","BuildSettingsList",0),
            (N+"UI.ModernConfigMenuUI","RebuildSearchIndex",0),(N+"UI.ModernConfigMenuUI","RebuildUI",0),
            (N+"UI.FontManager","Initialize",1)})
            Patch(h,Method(a.GetType(t),n,argc),pre:nameof(TimerStart),post:nameof(TimerEnd));
        // Larger minimum heights are limited to controls explicitly laid out in the two content scroll views.
        Patch(h,Method(menuType,"CalculateWindowBounds",0),pre:nameof(WindowPrefix),post:nameof(WindowPostfix),final:nameof(WindowFault));
        Patch(h,Method(menuType,"BuildSidebarModList",0),post:nameof(SidebarBuilt));
        Patch(h,Method(menuType,"BuildSettingsList",0),post:nameof(SettingsBuilt));
        installed.Add("MCM-CB05: responsive fullscreen sizing / touch targets");
        installed.Add("MCM-PERF02: retain stock viewport culling, measure sidebar construction (full row virtualization pending)");
        installed.Add("MCM-PERF07/09: idle tick gate + phase diagnostics");
    }
    static MethodInfo? Method(Type? t,string n,int c)
    {
        var ms=t?.GetMethods(All|BindingFlags.DeclaredOnly).Where(m=>m.Name==n&&m.GetParameters().Length==c).ToArray();
        return ms?.Length==1?ms[0]:null;
    }
    static bool Patch(Harmony h,MethodInfo? original,string? pre=null,string? post=null,string? trans=null,string? final=null)
    {
        if(original==null){Bootstrap.Warn("Optional performance/layout hook missing: "+(pre??post??trans));return false;}
        HarmonyMethod? H(string? n)=>n==null?null:new HarmonyMethod(typeof(Performance).GetMethod(n,All)!);
        try{h.Patch(original,H(pre),H(post),H(trans),H(final));return true;}
        catch(Exception e){Bootstrap.Warn("Optional hook skipped: "+original.Name+" "+e.GetBaseException().Message);return false;}
    }
    static byte[] ReadFont(string path)
    {
        if(!deferFonts||!File.Exists(path)||!(path.EndsWith(".ttf",StringComparison.OrdinalIgnoreCase)||path.EndsWith(".otf",StringComparison.OrdinalIgnoreCase)))return File.ReadAllBytes(path);
        var marker=new byte[1];deferredBytes.Add(marker,new PathRecord(path));return marker;
    }
    static void QueueFont<T>(T system,byte[] bytes) where T:class
    {
        if(deferredBytes.TryGetValue(bytes,out var path))
        {
            var q=queues.GetValue(system,_=>new FontQueue());lock(q)q.Paths.Add(path.Path);
            fontDeferred++;fontObjects.Add(new WeakReference<object>(system));deferredBytes.Remove(bytes);return;
        }
        typeof(T).GetMethod("AddFont",All,null,new[]{typeof(byte[])},null)!.Invoke(system,new object[]{bytes});
    }
    static IEnumerable<CodeInstruction> FontInitTranspiler(IEnumerable<CodeInstruction> instructions)
    {
        foreach(var c in instructions)
        {
            if(c.operand is MethodInfo m)
            {
                if(m.DeclaringType==typeof(File)&&m.Name=="ReadAllBytes"&&m.GetParameters().Length==1)
                {c.opcode=OpCodes.Call;c.operand=typeof(Performance).GetMethod(nameof(ReadFont),All);}
                else if(m.DeclaringType?.FullName=="FontStashSharp.FontSystem"&&m.Name=="AddFont"&&m.ReturnType==typeof(void)&&m.GetParameters().Length==1&&m.GetParameters()[0].ParameterType==typeof(byte[]))
                {c.opcode=OpCodes.Call;c.operand=typeof(Performance).GetMethod(nameof(QueueFont),All)!.MakeGenericMethod(m.DeclaringType);}
            }
            yield return c;
        }
    }
    static void LoadFonts(object __instance)
    {
        if(!queues.TryGetValue(__instance,out var q))return;
        lock(q)
        {
            if(q.Loading||q.Paths.Count==0)return;
            q.Loading=true;long t=Stopwatch.GetTimestamp();
            try
            {
                var add=__instance.GetType().GetMethod("AddFont",All,null,new[]{typeof(byte[])},null)!;
                // Read one file at a time. Preserve exact original registration order and language fallback.
                while(q.Paths.Count>0)
                {
                    var data=File.ReadAllBytes(q.Paths[0]);add.Invoke(__instance,new object[]{data});
                    q.Paths.RemoveAt(0);fontLoaded++;
                }
            }
            finally{q.Loading=false;Bootstrap.Record("font.materialize",t);}
        }
    }
    static void Invalidate(){layoutEpoch++;sampler=null;}
    static void TimerStart(ref long __state)=>__state=Stopwatch.GetTimestamp();
    static void TimerEnd(MethodBase __originalMethod,long __state)=>Bootstrap.Record(__originalMethod.DeclaringType?.Name+"."+__originalMethod.Name,__state);
    static object? Get(object? obj,string name)=>Bootstrap.Get(obj,name);
    static bool Set(object? obj,string name,object? val)=>Bootstrap.Set(obj,name,val);
    static double Num(object? o,double d=0)=>Bootstrap.Num(o,d);
    static string? LayoutKey(object obj)
    {
        if(Get(obj,"IsDirtyLayout") is not false)return null;
        var p=Get(obj,"Parent");
        var child=Get(obj,"Children") as IList;
        if(child!=null)foreach(var e in child)if(Get(e,"IsDirtyLayout") is not false)return null;
        return string.Join("|",Get(p,"Bounds"),Get(p,"Padding"),Get(obj,"Bounds"),Get(obj,"LocalOffset"),
            Get(obj,"Width"),Get(obj,"Height"),Get(obj,"MinWidth"),Get(obj,"MinHeight"),Get(obj,"MaxWidth"),Get(obj,"MaxHeight"),Get(obj,"Padding"),Get(obj,"Margin"),Get(obj,"ScrollOffset"),Get(obj,"Visibility"));
    }
    static bool LayoutPrefix(object __instance,bool __0,ref bool __state)
    {
        __state=true;
        // Forced resolves and new/dirty/moving instances are never suppressed.
        if(!enabled||__0)return true;
        var key=LayoutKey(__instance);if(key==null)return true;
        var state=layoutRecords.GetValue(__instance,_=>new LayoutRecord());
        if(state.Epoch==layoutEpoch&&state.Key==key){layoutSkipped++;__state=false;return false;}
        return true;
    }
    static void LayoutPostfix(object __instance,bool __state)
    {
        if(!__state)return;
        var key=LayoutKey(__instance);var state=layoutRecords.GetValue(__instance,_=>new LayoutRecord());
        state.Key=key;state.Epoch=layoutEpoch;
    }
    static void BeginDraw(ref long __state){__state=Stopwatch.GetTimestamp();drawDepth++;if(drawDepth==1)sampler=null;}
    static void EndDraw(long __state){Bootstrap.Record("menu.draw",__state);}
    static Exception? DrawFault(Exception? __exception){drawDepth=Math.Max(0,drawDepth-1);if(drawDepth==0)sampler=null;return __exception;}
    static bool SamplerPrefix<T>(ref T __result) where T:class
    {if(drawDepth>0&&sampler is T v){__result=v;return false;}return true;}
    static void SamplerPostfix<T>(T __result) where T:class
    {if(drawDepth>0&&sampler==null)sampler=__result;}
    static bool SearchPrefix(object __instance,string __0)
    {
        var s=searches.GetValue(__instance,_=>new SearchState());
        if(Get(__instance,"IsSearchTaskRunning") is true)
        {s.Pending=__0;s.Stale=!string.Equals(s.Running,__0,StringComparison.Ordinal);staleSearchSkipped++;return false;}
        s.Running=__0;s.Pending=null;s.Stale=false;return true;
    }
    static void SearchInvalidated(object __instance)
    {
        var s=searches.GetValue(__instance,_=>new SearchState());
        if(Get(__instance,"IsSearchTaskRunning") is true){s.Pending=Get(__instance,"SearchQuery") as string;s.Stale=true;}
    }
    static IEnumerable<CodeInstruction> SearchCompletionTranspiler(IEnumerable<CodeInstruction> codes)
    {
        // The audited worker writes PendingSearchResults, then SearchTaskCompleted,
        // and finally clears IsSearchTaskRunning. Preserve that publication protocol.
        CodeInstruction? prefix=null;
        foreach(var c in codes)
        {
            if(c.opcode==OpCodes.Volatile){if(prefix!=null)yield return prefix;prefix=c;continue;}
            if(c.opcode==OpCodes.Ldfld&&c.operand is FieldInfo f&&f.DeclaringType==menuType&&f.Name=="SearchTaskCompleted"&&f.FieldType==typeof(bool))
            {
                if(prefix!=null){c.labels.InsertRange(0,prefix.labels);c.blocks.InsertRange(0,prefix.blocks);prefix=null;}
                c.opcode=OpCodes.Call;c.operand=typeof(Performance).GetMethod(nameof(SearchCompletionAllowed),All);
            }
            else if(prefix!=null){yield return prefix;prefix=null;}
            yield return c;
        }
        if(prefix!=null)yield return prefix;
    }
    static bool SearchCompletionAllowed(object menu)
    {
        System.Threading.Thread.MemoryBarrier();
        bool ready=Get(menu,"SearchTaskCompleted") is true;
        return ready&&(!searches.TryGetValue(menu,out var state)||!state.Stale);
    }
    internal static void BeforeUpdate(object menu)
    {
        // Wait for stock completion before scheduling the latest request. No concurrent
        // writes to MCM's result slot and no live game access on worker threads.
        if(searches.TryGetValue(menu,out var s)&&s.Stale&&Get(menu,"SearchTaskCompleted") is true&&Get(menu,"IsSearchTaskRunning") is false)
        {
            var query=Get(menu,"SearchQuery") as string??s.Pending;
            Set(menu,"SearchTaskCompleted",false);Set(menu,"PendingSearchResults",null);
            s.Stale=false;s.Pending=null;
            if(Get(menu,"IsSearchActive") is true&&query!=null)Bootstrap.Invoke(menu,"TriggerAsyncSearch",query);
        }
        layoutEpoch++; // only coalesce within one UI update, not across mutable frames
    }
    internal static void AfterUpdate(object menu)
    {
        if(searches.TryGetValue(menu,out var s)&&s.Pending!=null&&Get(menu,"IsSearchTaskRunning") is false&&Get(menu,"SearchTaskCompleted") is not true)
        {
            var query=Get(menu,"SearchQuery") as string??s.Pending;
            s.Pending=null;s.Stale=false;
            Bootstrap.Invoke(menu,"TriggerAsyncSearch",query);
        }
        if(++tick%120==0&&Get(menu,"ActiveModal")==null)TrimTextCaches();
    }
    internal static void MenuOpened(object menu){currentMenu=menu;layoutEpoch++;firstMenu=false;}
    internal static void MenuClosed(){currentMenu=null;layoutEpoch++;sampler=null;TrimTextCaches();}
    static void TrimTextCaches()
    {
        try
        {
            // Only caches of pure measurements/parsed text; never dispose active textures or atlas pages.
            if(Get(fontManager,"ParseTextCache") is IDictionary parsed&&parsed.Count>2048){parsed.Clear();cacheTrim++;}
            if(Get(fontManager,"FontCache") is IDictionary fonts)
                foreach(DictionaryEntry item in fonts)
                    if(Get(item.Value,"MeasureCache") is IDictionary measure&&measure.Count>2048){measure.Clear();cacheTrim++;}
            fontObjects.RemoveAll(w=>!w.TryGetTarget(out _));
        }catch(Exception e){Bootstrap.Warn("Text cache trim: "+e.GetBaseException().Message);}
    }
    // Fullscreen remains the user's choice. Avoid oversized configured windows on small viewports.
    static void WindowPrefix(object __instance,ref float? __state)
    {
        __state=null;
        var config=Get(__instance,"Config");
        if(Get(config,"FullscreenMode") is true)return;
        if(Get(config,"WindowSizeScale") is float value&&value>1.0f)
        {__state=value;Set(config,"WindowSizeScale",1.0f);}
    }
    static void WindowPostfix(object __instance,float? __state){RestoreWindow(__instance,__state);}
    static Exception? WindowFault(object __instance,float? __state,Exception? __exception){RestoreWindow(__instance,__state);return __exception;}
    static void RestoreWindow(object menu,float? old){if(old.HasValue)Set(Get(menu,"Config"),"WindowSizeScale",old.Value);}
    static void SidebarBuilt(object __instance)=>ExpandTouchRows(Get(__instance,"ModListLayout"));
    static void SettingsBuilt(object __instance)=>ExpandTouchRows(Get(__instance,"SettingsLayout"));
    static void ExpandTouchRows(object? layout)
    {
        // Limit the change to existing row containers; never alter third-party complex controls.
        if(layout==null||Get(layout,"Children") is not IList children)return;
        foreach(var row in children)
        {
            if(row==null||touchLayouts.TryGetValue(row,out _))continue;
            var type=row.GetType().Name;
            if(type!="ButtonControl"&&type!="CardSettingRow")continue;
            if(Get(row,"MinHeight") is int minimum&&minimum<44)
            {
                Set(row,"MinHeight",44);
                if(Get(row,"Height") is int height&&height>0&&height<44)Set(row,"Height",44);
                Bootstrap.Invoke(row,"MarkDirtyLayout");
            }
            touchLayouts.Add(row,new TouchLayout{Applied=true});
        }
    }
    internal static void Status()=>Bootstrap.Log($"Font registrations deferred={fontDeferred}, realized={fontLoaded}; layout-coalesced={layoutSkipped}; bounded cache trims={cacheTrim}; coalesced search requests={staleSearchSkipped}; draw depth={drawDepth}. Full virtual row construction and physical acceptance remain pending.");
}
