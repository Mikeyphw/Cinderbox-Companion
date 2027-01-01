using System.Reflection;
using McmCinderboxCompat;
using HarmonyLib;
using System.Reflection.Emit;
using ModernConfigMenu.Framework.Models;
static class Program
{
    const BindingFlags Flags=BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static Type B=typeof(Bootstrap);
    static Type P=B.Assembly.GetType("McmCinderboxCompat.Performance")!;
    static Type M=B.Assembly.GetType("McmCinderboxCompat.MobileUI")!;
    static Type O=B.Assembly.GetType("McmCinderboxCompat.OrderingCache")!;
    static Type K=B.Assembly.GetType("McmCinderboxCompat.PlatformIme")!;
    delegate bool MatchDelegate(ReadOnlySpan<char> query,ReadOnlySpan<char> text,out int score);
    static int matchCalls;
    static bool MatchFixture(ReadOnlySpan<char> q,ReadOnlySpan<char> text,out int score)
    {matchCalls++;score=text.IndexOf(q,StringComparison.OrdinalIgnoreCase);return score>=0;}
    static Func<SidebarMenu,List<(int,RegisteredMod,int)>.Enumerator> BuildFixture()
    {
        var type=typeof(List<(int,RegisteredMod,int)>);
        var dm=new DynamicMethod("VirtualSidebarFixture",typeof(List<(int,RegisteredMod,int)>.Enumerator),new[]{typeof(SidebarMenu)},B.Module,true);
        var gen=dm.GetILGenerator();
        for(int i=0;i<4;i++)gen.DeclareLocal(typeof(int));
        var local=gen.DeclareLocal(type);
        var codes=new[]{
            new CodeInstruction(OpCodes.Newobj,type.GetConstructor(Type.EmptyTypes)!),
            new CodeInstruction(OpCodes.Stloc_S,local),
            new CodeInstruction(OpCodes.Ldarg_0),new CodeInstruction(OpCodes.Ldloc_S,local),
            new CodeInstruction(OpCodes.Callvirt,typeof(SidebarMenu).GetMethod("Fill")!),
            new CodeInstruction(OpCodes.Ldloc_S,local),new CodeInstruction(OpCodes.Callvirt,type.GetMethod("GetEnumerator")!),
            new CodeInstruction(OpCodes.Ret)};
        var result=((IEnumerable<CodeInstruction>)Call(M,"SliceIL",codes,gen)!).ToArray();
        foreach(var c in result)
        {
            foreach(var label in c.labels)gen.MarkLabel(label);
            switch(c.operand)
            {
                case null:gen.Emit(c.opcode);break;
                case LocalBuilder lb:gen.Emit(c.opcode,lb);break;
                case Label label:gen.Emit(c.opcode,label);break;
                case ConstructorInfo ctor:gen.Emit(c.opcode,ctor);break;
                case MethodInfo method:gen.Emit(c.opcode,method);break;
                default:throw new Exception("Unexpected IL operand "+c.operand);
            }
        }
        return dm.CreateDelegate<Func<SidebarMenu,List<(int,RegisteredMod,int)>.Enumerator>>();
    }
    static List<int> Collect(List<(int,RegisteredMod,int)>.Enumerator en)
    {var result=new List<int>();while(en.MoveNext())result.Add(en.Current.Item1);return result;}

    static void Set(Type t,string n,object? v)=>t.GetField(n,Flags)!.SetValue(null,v);
    static object? Call(Type t,string n,params object?[] args)=>t.GetMethod(n,Flags)!.Invoke(null,args);
    static void Check(bool result,string name){if(!result)throw new Exception(name);Console.WriteLine("PASS "+name);}
    static void Main()
    {
        Set(B,"game",typeof(FakeGame));Set(B,"ui",typeof(FakeUI));
        FakeGame.options.uiScale=.9;
        var plain=((int,int))Call(B,"Normalize",900,450)!;Check(plain==(1000,500),"raw UI scale normalization");
        Set(B,"captureMenu",new object());
        FakeUI.ActiveScale=1.25;
        FakeUI.ActiveTransform=new Matrix {M11=1.125,M22=1.125,M41=100,M42=50};
        var transformed=((int,int))Call(B,"Normalize",900,450)!;
        Check(transformed==(1000,500),"inverse animation translation and scale");
        Set(B,"direct",true);Set(B,"active",true);Set(B,"down",true);Set(B,"ticks",10);Set(B,"releaseFrame",-1);
        Check((bool)Call(B,"FilterClick")! == false,"duplicate simulated click blocked");
        Set(B,"dispatching",true);Check((bool)Call(B,"FilterClick")!,"owned direct click allowed");
        Set(B,"dispatching",false);Set(B,"down",false);Set(B,"captureMenu",null);
        Check((bool)Call(B,"FilterClick")!,"physical mouse remains enabled outside capture");
        var menu=new SearchFixture();
        Check((bool)Call(P,"SearchPrefix",menu,"initial")!,"first search admitted");
        menu.IsSearchTaskRunning=true;menu.SearchQuery="latest";
        Check(!(bool)Call(P,"SearchPrefix",menu,"latest")!,"second search coalesced");
        menu.SearchTaskCompleted=true;
        Check(!(bool)Call(P,"SearchCompletionAllowed",menu)!,"stale result not published");
        menu.IsSearchTaskRunning=false;
        Call(P,"BeforeUpdate",menu);
        Check(menu.PendingSearchResults==null&&!menu.SearchTaskCompleted&&menu.Request=="latest","latest search dispatched after worker completion");
        var textBox=new TextFixture();
        Call(B,"CompleteNativeSelection",textBox);
        Check(textBox.Selected&&!textBox.ShowVirtualKeyboard,"IME completion selects textbox without reopening virtual keyboard");
        Set(P,"deferFonts",true);
        var temp=Path.Combine(Path.GetTempPath(),Guid.NewGuid()+".ttf");File.WriteAllBytes(temp,new byte[]{1,2,3,4});
        try
        {
            var marker=(byte[])Call(P,"ReadFont",temp)!;
            Check(marker.Length==1,"font bytes deferred");
            var fs=new FontFixture();
            P.GetMethod("QueueFont",Flags)!.MakeGenericMethod(typeof(FontFixture)).Invoke(null,new object[]{fs,marker});
            Check(fs.Data.Count==0,"font registration deferred");
            Call(P,"LoadFonts",fs);
            Check(fs.Data.Count==1&&fs.Data[0].SequenceEqual(new byte[]{1,2,3,4}),"font bytes realized unchanged");
            Call(P,"LoadFonts",fs);Check(fs.Data.Count==1,"font realization idempotent");
        }
        finally{File.Delete(temp);}
        var window=((int,int))Call(M,"Range",10000,24000,480,48)!;
        Check(window==(492,27),"10k sidebar creates only visible rows and overscan");
        Check(((int,int))Call(M,"Range",3,0,480,48)! == (0,3),"small sidebar retains all rows");
        var tail=((int,int))Call(M,"Range",10000,999999,480,48)!;
        Check(tail.Item1+tail.Item2==10000&&tail.Item2<=27,"sidebar tail bounded and complete");
        int top=(int)Call(M,"SpacerHeight",492,48,4)!;
        int bottom=(int)Call(M,"SpacerHeight",10000-492-27,48,4)!;
        Check(top+bottom+27*44+28*4==10000*48-4,"virtual spacers preserve exact scroll extent");
        var fixture=new SidebarMenu();Set(M,"virtualReady",true);
        var list=Enumerable.Range(0,10000).Select(i=>(i,new RegisteredMod{Id=i},0)).ToList();
        fixture.Mods=list;
        var build=BuildFixture();
        var actual=Collect(build(fixture));
        Check(actual.Count==27&&actual[0]==492&&actual[^1]==518&&fixture.FilterCalls==1,"executed transpiler produces exact bounded initial rows");
        var state=Call(M,"S",fixture)!;var stateType=state.GetType();
        stateType.GetField("Recycling")!.SetValue(state,true);
        fixture.ModScrollView.ScrollOffset=48000;
        fixture.IsGamepadNavigationActive=true;
        actual=Collect(build(fixture));
        Check(actual.Count==27&&actual[0]==992&&fixture.FilterCalls==1,"controller window skips entire stock filter and sort block");
        fixture.IsSearchActive=true;fixture.SearchQuery="changed";
        actual=Collect(build(fixture));
        Check(actual.Count==27&&fixture.FilterCalls==2,"query change invalidates cached ordered list");
        fixture.SelectedCategory="favorites";
        actual=Collect(build(fixture));
        Check(fixture.FilterCalls==3,"category change invalidates cached ordered list");
        fixture.Mods.Add((10000,new RegisteredMod{Id=10000},0));
        actual=Collect(build(fixture));
        Check(fixture.FilterCalls==4,"mod count change invalidates cached ordered list");
        stateType.GetField("Recycling")!.SetValue(state,false);
        actual=Collect(build(fixture));
        Check(fixture.FilterCalls==5,"ordinary stock rebuild never reuses stale model snapshot");
        Check((int)Call(M,"NextPosition",9998,1,10000)! ==9999&& (int)Call(M,"NextPosition",9999,1,10000)! ==-1,"controller reaches final logical row without wrap");
        Check((int)Call(M,"NextPosition",0,-1,10000)! ==-1,"controller can leave top row for sidebar header");
        Check((int)Call(M,"RevealOffset",500,48,480,0,480000)! ==23578,"offscreen controller target computes bounded reveal");
        Check((bool)Call(O,"Bind",typeof(Program).GetMethod(nameof(MatchFixture),Flags))!,"bind exact span-based matcher");
        var match=O.GetMethod("Match",Flags)!.CreateDelegate<MatchDelegate>();
        Check(match("abc","xxabc",out var score)&&score==2&&matchCalls==1,"fuzzy cache preserves result and score");
        Check(match("abc","xxabc",out score)&&score==2&&matchCalls==1,"repeat fuzzy lookup avoids original matcher");
        Check(!match("xyz","xxabc",out score)&&!match("xyz","xxabc",out score)&&matchCalls==2,"negative fuzzy matches cached independently");
        var sort=O.GetMethod("Sort",Flags)!.MakeGenericMethod(typeof((int,RegisteredMod,int)));
        int compares=0;Comparison<(int,RegisteredMod,int)> comparison=(a,b)=>{compares++;return b.Item3.CompareTo(a.Item3);};
        var listA=new List<(int,RegisteredMod,int)>{(0,list[0].Item2,4),(1,list[1].Item2,9),(2,list[2].Item2,1)};
        var listB=listA.ToList();sort.Invoke(null,new object[]{listA,comparison,fixture,0});
        int previous=compares;sort.Invoke(null,new object[]{listB,comparison,fixture,0});
        Check(compares==previous&&listA.SequenceEqual(listB),"identical sort input reuses exact original output");
        listB=new(){(0,list[0].Item2,10),(1,list[1].Item2,9),(2,list[2].Item2,1)};
        sort.Invoke(null,new object[]{listB,comparison,fixture,0});
        Check(compares>previous&&listB[0].Item1==0,"changed score invalidates sort memo");
        var dates=new List<(int,RegisteredMod,int)>{(0,list[0].Item2,0),(1,list[1].Item2,0)};
        Comparison<(int,RegisteredMod,int)> byDate=(a,b)=>b.Item2.InstallDate.CompareTo(a.Item2.InstallDate);
        sort.Invoke(null,new object[]{dates,byDate,fixture,1});
        list[1].Item2.InstallDate=new DateTime(2027,1,1);
        dates=new(){(0,list[0].Item2,0),(1,list[1].Item2,0)};
        sort.Invoke(null,new object[]{dates,byDate,fixture,1});
        Check(dates[0].Item1==1,"mutated date invalidates sort memo");
        Check(((int,string))Call(K,"SafeHeight",1000,1000,2000,500,2000)! ==(750,"android-window"),"Android screen pixels normalized to game viewport");
        Check(((int,string))Call(K,"SafeHeight",600,1000,2000,400,1000)! ==(600,"android-window"),"measured resize not double counted");
        Check(((int,string))Call(K,"SafeHeight",600,1000,2000,0,0)! ==(600,"viewport-resize"),"resize fallback independent of native ABI");
        Check(((int,string))Call(K,"SafeHeight",1000,1000,2000,0,0)! ==(400,"safe-area-estimate"),"no native ABI still reserves landscape keyboard region");
        Check(((int,string))Call(K,"SafeHeight",1000,1000,500,0,0)! ==(480,"safe-area-estimate"),"portrait safe-area fallback");
        Check((int)Call(M,"Gesture",100d,1,1,1d,true)! == 1,"quick touch is normal tap");
        Check((int)Call(M,"Gesture",600d,1,1,1d,false)! == 2,"stationary hold is dedicated long press");
        Check((int)Call(M,"Gesture",600d,0,30,1d,false)! == 1,"swipe beats long press");
        Check((int)Call(M,"Gesture",300d,0,0,1d,false)! == 0,"hold pending until threshold");
        Check((int)Call(M,"KeyboardShift",1000,1000,400,1d,850)! == 266,"overlay IME keeps focused field above keyboard");
        Check((int)Call(M,"KeyboardShift",600,1000,400,1d,580)! == 0,"resized viewport avoids double applying IME");
        Check((int)Call(M,"KeyboardShift",1000,1000,0,1d,850)! == 0,"closed keyboard leaves layout unchanged");
        Check(((int,int,int))Call(M,"NavGeometry",540,true,false)! == (68,732,68),"collapsed left navigation reclaims 192 units");
        Check(((int,int,int))Call(M,"NavGeometry",540,false,true)! == (260,540,0),"right navigation preserves original width");
        Check(!(bool)Call(M,"OverBudget",2,16L*1024*1024)! && (bool)Call(M,"OverBudget",3,1L)!,"atlas eviction budget");
        var order=new List<string>();var texture=new TextureFixture(order);
        Call(M,"ReleaseAtlases",(Action)(()=>order.Add("invalidate")),new Action[]{()=>order.Add("reset 1"),()=>order.Add("reset 2")},new IDisposable[]{texture});
        Check(order.SequenceEqual(new[]{"invalidate","reset 1","reset 2","dispose"}),"atlas release invalidates and resets all owners before texture disposal");
        order.Clear();
        try{Call(M,"ReleaseAtlases",(Action)(()=>order.Add("invalidate")),new Action[]{()=>throw new InvalidOperationException()},new IDisposable[]{texture});}catch(TargetInvocationException){}
        Check(!order.Contains("dispose"),"failed reset never disposes attached texture");
        Console.WriteLine("Managed compatibility fixtures passed.");
    }
    public static class FakeGame{public static Options options=new();}
    public class Options{public double uiScale;}
    public static class FakeUI{public static Matrix ActiveTransform;public static double ActiveScale=1;}
    public struct Matrix{public double M11,M22,M41,M42,M12,M21;}
    public class SearchFixture
    {
        public bool IsSearchTaskRunning,SearchTaskCompleted,IsSearchActive=true;
        public object? PendingSearchResults=new object();
        public string SearchQuery="initial";public string? Request;
        public void TriggerAsyncSearch(string q){Request=q;}
    }
    public class TextFixture
    {
        public bool Selected,ShowVirtualKeyboard=true;
        public void SelectMe(bool? forceVirtual){Selected=true;ShowVirtualKeyboard=forceVirtual??true;}
    }
    public class SidebarMenu
    {
        public object ModListLayout=new();public SidebarView ModScrollView=new();
        public List<(int,RegisteredMod,int)> Mods=new();
        public bool IsGamepadNavigationActive,IsSearchActive;
        public string SearchQuery="",SelectedCategory="all";
        public int FilterCalls;
        public void Fill(List<(int,RegisteredMod,int)> list){FilterCalls++;list.AddRange(Mods);}
    }
    public class SidebarView{public int ScrollOffset=24000,Height=480;}
    public class TextureFixture(List<string> order):IDisposable{public int Width=1024,Height=1024;public void Dispose()=>order.Add("dispose");}
    public class FontFixture
    {public List<byte[]> Data=new();public void AddFont(byte[] b)=>Data.Add(b);}
}
