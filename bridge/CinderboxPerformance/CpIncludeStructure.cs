using System.Collections;
using System.Diagnostics;
using System.Reflection;
using System.Linq.Expressions;

namespace CinderboxPerformance;

// CP11: session-only lexical plans, never CP token objects. The audited lexer
// returns an ordinary LinkedList and migrations mutate its nodes after return.
internal sealed class CpIncludeStructure
{
    private const int MaxInput = 4096, MaxNodes = 128, MaxDepth = 16;
    private static readonly char[] Special = ['{', '}', ':', '|'];
    private readonly int maxEntries;
    private readonly long maxBytes;
    private readonly Type literalType, tokenType, inputType, listType;
    private readonly Func<string, object> makeLiteral;
    private readonly Func<string, object?, bool, object> makeToken;
    private readonly Func<Array, object> makeInput;
    private readonly Func<object, string> getText, getName;
    private readonly Func<object, object?> getArgs;
    private readonly Func<object, bool> getBraces;
    private readonly Func<object, Array> getParts;
    private readonly Func<Node[], Array> buildParts;
    private readonly Func<object?, object> makeSingle;
    private readonly Func<Array, object> makeList;
    private readonly object gate = new();
    private enum Kind { Literal, Token, Input }
    private sealed record Node(Kind Kind, string Text, bool Implied, Node[]? Parts);
    private readonly record struct Key(string Raw, bool Implied, bool Trim);
    private sealed record Entry(Key Key, Node[] Nodes, long Bytes);
    private readonly Dictionary<Key, LinkedListNode<Entry>> index = new();
    private readonly LinkedList<Entry> lru = new();
    private const int HistoryLimit = 8192;
    private const long HistoryBudget = 4L * 1024 * 1024;
    private sealed record Seen(Key Key, long Bytes, bool Rejected);
    private readonly Dictionary<Key, LinkedListNode<Seen>> history = new();
    private readonly LinkedList<Seen> recent = new();
    private int entryLimit;
    private long byteLimit, historyBytes, firstSeen, repeatSeen, suppressed, growths;
    private volatile bool enabled = true;
    private long bytes, fast, hits, misses, stores, evictions, rejected, failures, replayTicks, captureTicks, originalTicks, originalCalls;

    internal CpIncludeStructure(Type tokenInterface, Type literalType, Type tokenType, Type inputType,
        int maxEntries = 4096, long maxBytes = 8L * 1024 * 1024, int initialEntries = 512, long initialBytes = 2L * 1024 * 1024)
    {
        this.maxEntries = maxEntries; this.maxBytes = maxBytes;
        entryLimit = Math.Min(Math.Max(1, initialEntries), maxEntries); byteLimit = Math.Min(Math.Max(1, initialBytes), maxBytes);
        this.literalType = literalType;
        this.tokenType = tokenType; this.inputType = inputType;
        if (!tokenInterface.IsInterface || !tokenInterface.IsAssignableFrom(literalType) ||
            !tokenInterface.IsAssignableFrom(tokenType) || !tokenInterface.IsAssignableFrom(inputType))
            throw new InvalidOperationException("unexpected lexical interface");
        listType = typeof(LinkedList<>).MakeGenericType(tokenInterface);
        var literalCtor = literalType.GetConstructor([typeof(string)]) ?? throw new InvalidOperationException("literal constructor");
        var tokenCtor = tokenType.GetConstructor([typeof(string), inputType, typeof(bool)]) ?? throw new InvalidOperationException("token constructor");
        var inputCtor = inputType.GetConstructor([tokenInterface.MakeArrayType()]) ?? throw new InvalidOperationException("input constructor");
        // Build exact-signature delegates once; installation probes exercise the actual pinned
        // lexer and all constructor/getter paths. A runtime without compiled delegates refuses CP11 only.
        if (!System.Runtime.CompilerServices.RuntimeFeature.IsDynamicCodeCompiled) throw new PlatformNotSupportedException("compiled lexical delegates unavailable");
        var text = Expression.Parameter(typeof(string));
        var args = Expression.Parameter(typeof(object));
        var implied = Expression.Parameter(typeof(bool));
        var parts = Expression.Parameter(typeof(Array));
        makeLiteral = Expression.Lambda<Func<string, object>>(Expression.Convert(Expression.New(literalCtor, text), typeof(object)), text).Compile();
        makeToken = Expression.Lambda<Func<string, object?, bool, object>>(Expression.Convert(Expression.New(tokenCtor, text,
            Expression.Convert(args, inputType), implied), typeof(object)), text, args, implied).Compile();
        makeInput = Expression.Lambda<Func<Array, object>>(Expression.Convert(Expression.New(inputCtor,
            Expression.Convert(parts, tokenInterface.MakeArrayType())), typeof(object)), parts).Compile();
        getText = Getter<string>(Property(literalType, "Text", typeof(string)));
        getName = Getter<string>(Property(tokenType, "Name", typeof(string)));
        getArgs = Getter<object?>(Property(tokenType, "InputArgs", inputType));
        getBraces = Getter<bool>(Property(tokenType, "ImpliedBraces", typeof(bool)));
        getParts = Getter<Array>(Property(inputType, "Parts", tokenInterface.MakeArrayType()));
        // These are our own closed helpers, not generic Harmony targets.
        makeList = typeof(CpIncludeStructure).GetMethod(nameof(MakeList), BindingFlags.Static | BindingFlags.NonPublic)!
            .MakeGenericMethod(tokenInterface).CreateDelegate<Func<Array, object>>();
        makeSingle = typeof(CpIncludeStructure).GetMethod(nameof(MakeSingle), BindingFlags.Static | BindingFlags.NonPublic)!
            .MakeGenericMethod(tokenInterface).CreateDelegate<Func<object?, object>>();
        buildParts = typeof(CpIncludeStructure).GetMethod(nameof(BuildParts), BindingFlags.Instance | BindingFlags.NonPublic)!
            .MakeGenericMethod(tokenInterface).CreateDelegate<Func<Node[], Array>>(this);
    }

    private static Func<object, T> Getter<T>(PropertyInfo p)
    {
        var instance = Expression.Parameter(typeof(object));
        return Expression.Lambda<Func<object, T>>(Expression.Convert(Expression.Property(Expression.Convert(instance, p.DeclaringType!), p), typeof(T)), instance).Compile();
    }

    private static PropertyInfo Property(Type type, string name, Type expected)
    {
        var p = type.GetProperty(name);
        return p?.PropertyType == expected && p.GetMethod != null && p.GetIndexParameters().Length == 0
            ? p : throw new InvalidOperationException("lexical property shape: " + name);
    }
    private static object MakeList<T>(Array items) => new LinkedList<T>((T[])items);
    private static object MakeSingle<T>(object? item)
    {
        var list = new LinkedList<T>();
        if (item != null) list.AddLast((T)item);
        return list;
    }

    // Narrow shortcuts independently verified against the pinned original at install.
    // No delimiter, brace, empty/malformed input or token evaluation is optimized here.
    private static bool Simple(string raw, bool implied, bool trim, out string text)
    {
        text = raw;
        if (raw.Length == 0 || raw.IndexOfAny(Special) >= 0) return false;
        if (implied || trim) text = raw.Trim();
        return !implied || text.Length != 0;
    }

    private object SimpleResult(string text, bool implied, bool trim) =>
        makeSingle(implied ? makeToken(text, null, true) : trim && text.Length == 0 ? null : makeLiteral(text));

    internal bool TryReplay(string? raw, bool implied, bool trim, out object? result)
    {
        result = null;
        if (!enabled || raw == null || raw.Length > MaxInput) return false;
        long start = Stopwatch.GetTimestamp();
        try
        {
            if (Simple(raw, implied, trim, out string text))
            {
                result = SimpleResult(text, implied, trim);
                Interlocked.Increment(ref fast);
            }
            else
            {
                Node[] plan;
                lock (gate)
                {
                    if (!enabled) return false;
                    if (!index.TryGetValue(new Key(raw, implied, trim), out var entry)) { misses++; return false; }
                    lru.Remove(entry); lru.AddFirst(entry);
                    plan = entry.Value.Nodes;
                }
                result = Materialize(plan);
                Interlocked.Increment(ref hits);
            }
            Interlocked.Add(ref replayTicks, Stopwatch.GetTimestamp() - start);
            return true;
        }
        catch
        {
            lock (gate)
            {
                var key = new Key(raw, implied, trim);
                if (index.TryGetValue(key, out var entry)) Remove(entry);
                if (enabled) Remember(key, true);
            }
            Interlocked.Increment(ref failures);
            result = null;
            return false;
        }
    }

    internal void ObserveOriginal(long start)
    {
        Interlocked.Increment(ref originalCalls);
        Interlocked.Add(ref originalTicks, Stopwatch.GetTimestamp() - start);
    }

    internal void Capture(string raw, bool implied, bool trim, object original)
    {
        if (!enabled || raw.Length > MaxInput || original.GetType() != listType || Simple(raw, implied, trim, out _)) return;
        var key = new Key(raw, implied, trim);
        lock (gate)
        {
            if (!enabled || maxEntries <= 0 || index.ContainsKey(key)) return;
            if (!history.TryGetValue(key, out var seen)) { firstSeen++; Remember(key, false); return; }
            recent.Remove(seen); recent.AddFirst(seen);
            if (seen.Value.Rejected) { suppressed++; return; }
            repeatSeen++;
        }
        long start = Stopwatch.GetTimestamp();
        try
        {
            long cost = 256 + 2L * raw.Length;
            int count = 0;
            Node[] plan = ReadParts((IEnumerable)original, 0, ref count, ref cost);
            if (cost > maxBytes) throw new InvalidOperationException("lexical plan budget");
            lock (gate)
            {
                if (!enabled || maxEntries <= 0) return;
                if (index.ContainsKey(key)) return;
                bool grew = false;
                while (index.Count >= entryLimit && entryLimit < maxEntries)
                { entryLimit = Math.Min(maxEntries, entryLimit * 2); grew = true; }
                while (bytes > byteLimit - cost && byteLimit < maxBytes)
                { byteLimit = Math.Min(maxBytes, Math.Max(1, byteLimit * 2)); grew = true; }
                if (grew) growths++;
                while (lru.Last is { } last && (index.Count >= entryLimit || bytes > byteLimit - cost))
                { Remove(last); evictions++; }
                index.Add(key, lru.AddFirst(new Entry(key, plan, cost)));
                bytes += cost; stores++;
            }
        }
        catch { lock (gate) if (enabled) Remember(key, true); Interlocked.Increment(ref rejected); }
        finally { Interlocked.Add(ref captureTicks, Stopwatch.GetTimestamp() - start); }
    }

    private Node[] ReadParts(IEnumerable source, int depth, ref int count, ref long cost)
    {
        var nodes = new List<Node>();
        foreach (object? item in source)
        {
            if (item == null) throw new InvalidOperationException("null lexical node");
            nodes.Add(ReadNode(item, depth, ref count, ref cost));
        }
        return nodes.ToArray();
    }
    private void Charge(int depth, string text, ref int count, ref long cost)
    {
        cost += 128 + 2L * text.Length;
        if (++count > MaxNodes || depth > MaxDepth || cost > maxBytes)
            throw new InvalidOperationException("lexical plan budget");
    }
    private Node ReadNode(object item, int depth, ref int count, ref long cost)
    {
        Type type = item.GetType();
        if (type == literalType)
        {
            string text = getText(item);
            Charge(depth, text, ref count, ref cost);
            return new(Kind.Literal, text, false, null);
        }
        if (type == tokenType)
        {
            string name = getName(item);
            Charge(depth, name, ref count, ref cost);
            object? input = getArgs(item);
            Node[]? parts = input == null ? null : ReadInput(input, depth + 1, ref count, ref cost);
            return new(Kind.Token, name, getBraces(item), parts);
        }
        if (type == inputType)
            return new(Kind.Input, "", false, ReadInput(item, depth, ref count, ref cost));
        throw new InvalidOperationException("unknown lexical node");
    }
    private Node[] ReadInput(object input, int depth, ref int count, ref long cost)
    {
        if (input.GetType() != inputType) throw new InvalidOperationException("unknown input node");
        Charge(depth, "", ref count, ref cost);
        return ReadParts(getParts(input), depth + 1, ref count, ref cost);
    }
    private Array BuildParts<T>(Node[] nodes)
    {
        var result = new T[nodes.Length];
        for (int i = 0; i < nodes.Length; i++) result[i] = (T)Build(nodes[i]);
        return result;
    }
    private object Build(Node node) => node.Kind switch
    {
        Kind.Literal => makeLiteral(node.Text),
        Kind.Token => makeToken(node.Text, node.Parts == null ? null : makeInput(buildParts(node.Parts)), node.Implied),
        Kind.Input => makeInput(buildParts(node.Parts!)),
        _ => throw new InvalidOperationException("unknown plan node")
    };
    private object Materialize(Node[] plan) => makeList(buildParts(plan));

    // Run against the original pinned lexer before installing the ParseBits hook.
    // Compare types, order, exact text/name, implied flag and null-vs-empty input.
    internal bool CheckOriginal(string raw, bool implied, bool trim, object original)
    {
        try
        {
            if (original.GetType() != listType) return false;
            int count = 0; long cost = 0;
            var expected = ReadParts((IEnumerable)original, 0, ref count, ref cost);
            var actual = (IEnumerable)(Simple(raw, implied, trim, out string text) ? SimpleResult(text, implied, trim) : Materialize(expected));
            count = 0; cost = 0;
            return Equivalent(expected, ReadParts(actual, 0, ref count, ref cost));
        }
        catch { return false; }
    }
    private static bool Equivalent(Node[] a, Node[] b)
    {
        if (a.Length != b.Length) return false;
        for (int i = 0; i < a.Length; i++)
        {
            Node x = a[i], y = b[i];
            if (x.Kind != y.Kind || x.Text != y.Text || x.Implied != y.Implied) return false;
            if (x.Parts == null || y.Parts == null) { if (x.Parts != y.Parts) return false; }
            else if (!Equivalent(x.Parts, y.Parts)) return false;
        }
        return true;
    }
    private void Remove(LinkedListNode<Entry> entry)
    { index.Remove(entry.Value.Key); lru.Remove(entry); bytes -= entry.Value.Bytes; }
    private void Remember(Key key, bool failed)
    {
        long cost = 192 + 2L * key.Raw.Length;
        if (history.Remove(key, out var old)) { recent.Remove(old); historyBytes -= old.Value.Bytes; }
        while (recent.Last is { } tail && (history.Count >= HistoryLimit || historyBytes > HistoryBudget - cost))
        { history.Remove(tail.Value.Key); recent.Remove(tail); historyBytes -= tail.Value.Bytes; }
        history.Add(key, recent.AddFirst(new Seen(key, cost, failed))); historyBytes += cost;
    }
    internal void Stop() { lock (gate) { enabled = false; index.Clear(); lru.Clear(); history.Clear(); recent.Clear(); bytes = historyBytes = 0; } }
    internal object Report()
    {
        lock (gate) return new { fast = Interlocked.Read(ref fast), hits = Interlocked.Read(ref hits), misses, stores, evictions,
            rejected = Interlocked.Read(ref rejected), failures = Interlocked.Read(ref failures), entries = index.Count,
            estimatedBytes = bytes, maxEntries, maxBytes, entryLimit, byteLimit, firstSeen, repeatSeen, suppressed, growths,
            historyEntries = history.Count, historyBytes, historyLimit = HistoryLimit, historyBudget = HistoryBudget, compiledDelegates = true, originalCalls = Interlocked.Read(ref originalCalls),
            originalMs = Math.Round(Interlocked.Read(ref originalTicks) * 1000d / Stopwatch.Frequency, 3),
            replayMs = Math.Round(Interlocked.Read(ref replayTicks) * 1000d / Stopwatch.Frequency, 3),
            captureMs = Math.Round(Interlocked.Read(ref captureTicks) * 1000d / Stopwatch.Frequency, 3) };
    }
}
