using System.Reflection;
using System.Runtime.CompilerServices;

namespace McmCinderboxCompat;

/// <summary>Bounded exact-result memoization for the audited sidebar's pure fuzzy matcher and sort comparers.</summary>
internal static class OrderingCache
{
    internal delegate bool Matcher(ReadOnlySpan<char> query,ReadOnlySpan<char> candidate,out int score);
    static Matcher? matcher;
    static int hits,misses,sortHits,sortMisses;
    static long clock;
    const int QuerySlots=3,CandidateLimit=4096,SortLimit=20000;
    sealed class QueryMemo(string query)
    {
        public readonly string Query=query;
        public readonly Dictionary<string,(bool Match,int Score)> Values=new(StringComparer.Ordinal);
        public long Stamp;
    }
    static readonly List<QueryMemo> queries=new();
    internal static bool Bind(MethodInfo? method)
    {
        if(method==null)return false;
        try{matcher=method.CreateDelegate<Matcher>();return true;}catch{return false;}
    }
    internal static bool Match(ReadOnlySpan<char> query,ReadOnlySpan<char> candidate,out int score)
    {
        var original=matcher??throw new InvalidOperationException("Fuzzy matcher not bound");
        if(query.Length>64||candidate.Length>256)return original(query,candidate,out score);
        QueryMemo? memo=null;
        foreach(var q in queries)if(query.SequenceEqual(q.Query.AsSpan())){memo=q;break;}
        if(memo==null)
        {
            if(queries.Count==QuerySlots)queries.Remove(queries.MinBy(q=>q.Stamp)!);
            queries.Add(memo=new QueryMemo(query.ToString()));
        }
        memo.Stamp=++clock;
        var lookup=memo.Values.GetAlternateLookup<ReadOnlySpan<char>>();
        if(lookup.TryGetValue(candidate,out var cached)){hits++;score=cached.Score;return cached.Match;}
        bool result=original(query,candidate,out score);misses++;
        if(memo.Values.Count<CandidateLimit)lookup.TryAdd(candidate,(result,score));
        return result;
    }
    readonly record struct RowKey(int Tag,object Mod,int Score,DateTime Date)
    {
        public bool Same(RowKey other)=>Tag==other.Tag&&ReferenceEquals(Mod,other.Mod)&&Score==other.Score&&Date==other.Date;
    }
    sealed class SortMemo<T>
    {
        public required RowKey[] Input;
        public required T[] Output;
        public required Comparison<T> Comparer;
    }
    sealed class SortSlots{public readonly object?[] Slots=new object?[3];}
    static readonly ConditionalWeakTable<object,SortSlots> sortCache=new();
    static bool Key<T>(T entry,int mode,out RowKey key)
    {
        key=default;
        if(entry is not ITuple tuple||tuple[0] is not int tag||tuple[1] is not object mod||tuple[2] is not int score)return false;
        DateTime date=default;
        if(mode!=0)
        {
            if(Bootstrap.Get(mod,mode==1?"InstallDate":"LastModifiedDate") is not DateTime d)return false;
            date=d;
        }
        key=new(tag,mod,score,date);return true;
    }
    internal static void Sort<T>(List<T> list,Comparison<T> comparison,object menu,int mode)
    {
        if(mode<0||mode>2||list.Count>SortLimit){list.Sort(comparison);return;}
        var slots=sortCache.GetValue(menu,_=>new SortSlots());
        var memo=slots.Slots[mode] as SortMemo<T>;
        if(memo!=null&&memo.Comparer.Equals(comparison)&&memo.Input.Length==list.Count)
        {
            bool equal=true;
            for(int i=0;i<list.Count;i++)
                if(!Key(list[i],mode,out var key)||!key.Same(memo.Input[i])){equal=false;break;}
            if(equal)
            {
                // Exact same pre-sort sequence, comparator and keys: preserve even the
                // original unstable sort's tie order, rather than invent a new ordering.
                list.Clear();list.AddRange(memo.Output);sortHits++;return;
            }
        }
        var input=new RowKey[list.Count];
        for(int i=0;i<list.Count;i++)
            if(!Key(list[i],mode,out input[i])){slots.Slots[mode]=null;list.Sort(comparison);return;}
        list.Sort(comparison);sortMisses++;
        slots.Slots[mode]=new SortMemo<T>{Input=input,Output=list.ToArray(),Comparer=comparison};
    }
    internal static void Status()=>Bootstrap.Log($"Sidebar fuzzy memo hits={hits}, misses={misses}; exact sort reuse={sortHits}, sort builds={sortMisses}.");
}
