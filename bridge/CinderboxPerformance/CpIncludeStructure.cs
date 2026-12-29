using System.Collections;
using System.Diagnostics;
using System.Reflection;

namespace CinderboxPerformance;

// CP11: session-only lexical plans, never CP token objects. The audited lexer
// returns an ordinary LinkedList and migrations mutate its nodes after return.
internal sealed class CpIncludeStructure
{
    private const int MaxInput = 4096, MaxNodes = 128, MaxDepth = 16;
    private static readonly char[] Special = ['{', '}', ':', '|'];
    private readonly int maxEntries;
    private readonly long maxBytes;
    private readonly Type tokenInterface, literalType, tokenType, inputType, listType;
    private readonly ConstructorInfo literalCtor, tokenCtor, inputCtor;
    private readonly PropertyInfo textProp, nameProp, argsProp, bracesProp, partsProp;
    private readonly Func<Array, object> makeList;
    private readonly object gate = new();
    private enum Kind { Literal, Token, Input }
    private sealed record Node(Kind Kind, string Text, bool Implied, Node[]? Parts);
    private readonly record struct Key(string Raw, bool Implied, bool Trim);
    private sealed record Entry(Key Key, Node[] Nodes, long Bytes);
    private readonly Dictionary<Key, LinkedListNode<Entry>> index = new();
    private readonly LinkedList<Entry> lru = new();
    private bool enabled = true;
    private long bytes, fast, hits, misses, stores, evictions, rejected, failures, replayTicks, captureTicks, originalTicks, originalCalls;

    internal CpIncludeStructure(Type tokenInterface, Type literalType, Type tokenType, Type inputType,
        int maxEntries = 2048, long maxBytes = 8L * 1024 * 1024)
    {
        this.maxEntries = maxEntries; this.maxBytes = maxBytes;
        this.tokenInterface = tokenInterface; this.literalType = literalType;
        this.tokenType = tokenType; this.inputType = inputType;
        if (!tokenInterface.IsInterface || !tokenInterface.IsAssignableFrom(literalType) ||
            !tokenInterface.IsAssignableFrom(tokenType) || !tokenInterface.IsAssignableFrom(inputType))
            throw new InvalidOperationException("unexpected lexical interface");
        listType = typeof(LinkedList<>).MakeGenericType(tokenInterface);
        literalCtor = literalType.GetConstructor([typeof(string)]) ?? throw new InvalidOperationException("literal constructor");
        tokenCtor = tokenType.GetConstructor([typeof(string), inputType, typeof(bool)]) ?? throw new InvalidOperationException("token constructor");
        inputCtor = inputType.GetConstructor([tokenInterface.MakeArrayType()]) ?? throw new InvalidOperationException("input constructor");
        textProp = Property(literalType, "Text", typeof(string));
        nameProp = Property(tokenType, "Name", typeof(string));
        argsProp = Property(tokenType, "InputArgs", inputType);
        bracesProp = Property(tokenType, "ImpliedBraces", typeof(bool));
        partsProp = Property(inputType, "Parts", tokenInterface.MakeArrayType());
        // This is our own closed helper, not a generic Harmony target.
        makeList = typeof(CpIncludeStructure).GetMethod(nameof(MakeList), BindingFlags.Static | BindingFlags.NonPublic)!
            .MakeGenericMethod(tokenInterface).CreateDelegate<Func<Array, object>>();
    }

    private static PropertyInfo Property(Type type, string name, Type expected)
    {
        var p = type.GetProperty(name);
        return p?.PropertyType == expected && p.GetMethod != null && p.GetIndexParameters().Length == 0
            ? p : throw new InvalidOperationException("lexical property shape: " + name);
    }
    private static object MakeList<T>(Array items) => new LinkedList<T>((T[])items);

    // Narrow shortcuts independently verified against the pinned original at install.
    // No delimiter, brace, empty/malformed input or token evaluation is optimized here.
    private static Node[]? Simple(string raw, bool implied, bool trim)
    {
        if (raw.Length == 0 || raw.IndexOfAny(Special) >= 0) return null;
        if (implied)
        {
            string name = raw.Trim();
            return name.Length == 0 ? null : [new(Kind.Token, name, true, null)];
        }
        string value = trim ? raw.Trim() : raw;
        return trim && value.Length == 0 ? [] : [new(Kind.Literal, value, false, null)];
    }

    internal bool TryReplay(string? raw, bool implied, bool trim, out object? result)
    {
        result = null;
        if (raw == null || raw.Length > MaxInput) return false;
        long start = Stopwatch.GetTimestamp();
        try
        {
            Node[]? plan;
            bool simple;
            lock (gate)
            {
                if (!enabled) return false;
                plan = Simple(raw, implied, trim);
                simple = plan != null;
                if (!simple)
                {
                    var key = new Key(raw, implied, trim);
                    if (!index.TryGetValue(key, out var entry)) { misses++; return false; }
                    lru.Remove(entry); lru.AddFirst(entry);
                    plan = entry.Value.Nodes;
                }
            }
            result = Materialize(plan!);
            if (simple) Interlocked.Increment(ref fast);
            else Interlocked.Increment(ref hits);
            Interlocked.Add(ref replayTicks, Stopwatch.GetTimestamp() - start);
            return true;
        }
        catch
        {
            // A failed reconstruction never escapes to CP; discard the exact plan.
            lock (gate) if (index.TryGetValue(new(raw, implied, trim), out var entry)) Remove(entry);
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
        if (raw.Length > MaxInput || original.GetType() != listType || Simple(raw, implied, trim) != null) return;
        long start = Stopwatch.GetTimestamp();
        try
        {
            long cost = 256 + 2L * raw.Length;
            int count = 0;
            Node[] plan = ReadParts((IEnumerable)original, 0, ref count, ref cost);
            if (cost > maxBytes) { Interlocked.Increment(ref rejected); return; }
            lock (gate)
            {
                if (!enabled || maxEntries <= 0) return;
                var key = new Key(raw, implied, trim);
                if (index.TryGetValue(key, out var existing)) Remove(existing);
                while (lru.Last is { } last && (index.Count >= maxEntries || bytes > maxBytes - cost))
                { Remove(last); evictions++; }
                index.Add(key, lru.AddFirst(new Entry(key, plan, cost)));
                bytes += cost; stores++;
            }
        }
        catch { Interlocked.Increment(ref rejected); }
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
            string text = (string)textProp.GetValue(item)!;
            Charge(depth, text, ref count, ref cost);
            return new(Kind.Literal, text, false, null);
        }
        if (type == tokenType)
        {
            string name = (string)nameProp.GetValue(item)!;
            Charge(depth, name, ref count, ref cost);
            object? input = argsProp.GetValue(item);
            Node[]? parts = input == null ? null : ReadInput(input, depth + 1, ref count, ref cost);
            return new(Kind.Token, name, (bool)bracesProp.GetValue(item)!, parts);
        }
        if (type == inputType)
            return new(Kind.Input, "", false, ReadInput(item, depth, ref count, ref cost));
        throw new InvalidOperationException("unknown lexical node");
    }
    private Node[] ReadInput(object input, int depth, ref int count, ref long cost)
    {
        if (input.GetType() != inputType) throw new InvalidOperationException("unknown input node");
        Charge(depth, "", ref count, ref cost);
        return ReadParts((Array)partsProp.GetValue(input)!, depth + 1, ref count, ref cost);
    }
    private Array BuildParts(Node[] nodes)
    {
        Array result = Array.CreateInstance(tokenInterface, nodes.Length);
        for (int i = 0; i < nodes.Length; i++) result.SetValue(Build(nodes[i]), i);
        return result;
    }
    private object Build(Node node) => node.Kind switch
    {
        Kind.Literal => literalCtor.Invoke([node.Text]),
        Kind.Token => tokenCtor.Invoke([node.Text, node.Parts == null ? null : inputCtor.Invoke([BuildParts(node.Parts)]), node.Implied]),
        Kind.Input => inputCtor.Invoke([BuildParts(node.Parts!)]),
        _ => throw new InvalidOperationException("unknown plan node")
    };
    private object Materialize(Node[] plan) => makeList(BuildParts(plan));

    // Run against the original pinned lexer before installing the ParseBits hook.
    // Compare types, order, exact text/name, implied flag and null-vs-empty input.
    internal bool CheckOriginal(string raw, bool implied, bool trim, object original)
    {
        try
        {
            if (original.GetType() != listType) return false;
            int count = 0; long cost = 0;
            var expected = ReadParts((IEnumerable)original, 0, ref count, ref cost);
            var actual = (IEnumerable)Materialize(Simple(raw, implied, trim) ?? expected);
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
    internal void Stop() { lock (gate) { enabled = false; index.Clear(); lru.Clear(); bytes = 0; } }
    internal object Report()
    {
        lock (gate) return new { fast = Interlocked.Read(ref fast), hits = Interlocked.Read(ref hits), misses, stores, evictions,
            rejected = Interlocked.Read(ref rejected), failures = Interlocked.Read(ref failures), entries = index.Count,
            estimatedBytes = bytes, maxEntries, maxBytes, originalCalls = Interlocked.Read(ref originalCalls),
            originalMs = Math.Round(Interlocked.Read(ref originalTicks) * 1000d / Stopwatch.Frequency, 3),
            replayMs = Math.Round(Interlocked.Read(ref replayTicks) * 1000d / Stopwatch.Frequency, 3),
            captureMs = Math.Round(Interlocked.Read(ref captureTicks) * 1000d / Stopwatch.Frequency, 3) };
    }
}
