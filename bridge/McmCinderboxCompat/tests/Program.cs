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
        var en=typeof(List<(int,RegisteredMod,int)>).GetMethod("GetEnumerator")!;
        var il=new[]{new CodeInstruction(OpCodes.Callvirt,en)};
        var transformedIL=((IEnumerable<CodeInstruction>)Call(M,"SliceIL",(object)il)!).ToArray();
        Check(transformedIL.Length==3&&transformedIL[0].opcode==OpCodes.Ldarg_0&&((MethodInfo)transformedIL[1].operand).Name=="Slice","actual sorted enumerator receives virtual slice");
        var fixture=new SidebarMenu();Set(M,"virtualReady",true);
        var list=Enumerable.Range(0,10000).Select(i=>(i,new RegisteredMod{Id=i},0)).ToList();
        var slice=(List<(int,RegisteredMod,int)>)M.GetMethod("Slice",Flags)!.MakeGenericMethod(typeof((int,RegisteredMod,int))).Invoke(null,new object[]{list,fixture})!;
        Check(slice.Count==27&&slice[0].Item1==492&&slice[^1].Item2.Id==518,"virtual slice preserves original mod indices");
        fixture.IsGamepadNavigationActive=true;
        Check(ReferenceEquals(list,M.GetMethod("Slice",Flags)!.MakeGenericMethod(typeof((int,RegisteredMod,int))).Invoke(null,new object[]{list,fixture})),"gamepad navigation retains full row graph");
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
    public class SidebarMenu{public object ModListLayout=new();public SidebarView ModScrollView=new();public bool IsGamepadNavigationActive;}
    public class SidebarView{public int ScrollOffset=24000,Height=480;}
    public class TextureFixture(List<string> order):IDisposable{public int Width=1024,Height=1024;public void Dispose()=>order.Add("dispose");}
    public class FontFixture
    {public List<byte[]> Data=new();public void AddFont(byte[] b)=>Data.Add(b);}
}
