using System.Reflection;
using McmCinderboxCompat;
static class Program
{
    const BindingFlags Flags=BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static Type B=typeof(Bootstrap);
    static Type P=B.Assembly.GetType("McmCinderboxCompat.Performance")!;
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
    public class FontFixture
    {public List<byte[]> Data=new();public void AddFont(byte[] b)=>Data.Add(b);}
}
