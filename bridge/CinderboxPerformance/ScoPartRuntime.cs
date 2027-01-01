using System.Linq.Expressions;
using System.Reflection;
using System.Reflection.Emit;
using HarmonyLib;

namespace CinderboxPerformance;

// The pinned TokenString constructor builds two Select iterators and a
// transparent anonymous object per lexical part. Compile its part-production
// expression, not the complete mutable TokenString or patch instance.
internal sealed class ScoPartRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO10HF02";
    private readonly Harmony harmony = new(Owner);
    private static ScoPartRuntime? active;
    private ConstructorInfo? target;
    private FieldInfo? field;
    private MethodBase[] guards = [];
    private Type[]? arguments;
    private Delegate? factory;
    private string reason = "not installed";
    private long calls, native;

    internal static ScoPartRuntime? Install(Func<string, Type> need)
    {
        if (active != null) return null;
        var r = new ScoPartRuntime();
        try
        {
            var lex = need("Lexing.LexTokens.ILexToken");
            var token = need("Lexing.LexTokens.LexTokenToken");
            var input = need("Lexing.LexTokens.LexTokenInput");
            var text = need("Conditions.TokenString");
            var context = need("Tokens.IContext");
            var path = need("LogPathBuilder");
            var part = text.GetNestedType("TokenStringPart", BindingFlags.NonPublic)!;
            var enumerable = typeof(IEnumerable<>).MakeGenericType(lex);
            r.target = text.GetConstructor([enumerable, context, path]);
            var partCtor = part.GetConstructor([lex, text]);
            r.field = text.GetField("Parts", BindingFlags.NonPublic | BindingFlags.Instance);
            var has = token.GetMethod("HasInputArgs", Type.EmptyTypes);
            var args = token.GetProperty("InputArgs");
            var children = input.GetProperty("Parts");
            var name = token.GetProperty("Name");
            var with = path.GetMethod("With", [typeof(string[])]);
            var segments = path.GetProperty("Segments");
            var pathCtor = path.GetConstructor([typeof(string[])]);
            var pathEnumerableCtor = path.GetConstructor([typeof(IEnumerable<string>)]);
            if (r.target == null || partCtor == null || r.field?.FieldType != part.MakeArrayType() ||
                !r.field.IsInitOnly || !lex.IsAssignableFrom(token) || has?.ReturnType != typeof(bool) ||
                args?.PropertyType != input || children?.PropertyType != lex.MakeArrayType() ||
                name?.PropertyType != typeof(string) || with?.ReturnType != path || segments?.PropertyType != typeof(string[]) ||
                pathCtor == null || pathEnumerableCtor == null) return null;
            r.guards = [r.target, partCtor, has, args.GetMethod!, children.GetMethod!, name.GetMethod!, with, segments.GetMethod!, pathCtor, pathEnumerableCtor,
                .. text.GetNestedTypes(BindingFlags.NonPublic).Where(t => t.Name.Contains("DisplayClass", StringComparison.Ordinal) || t.Name == "<>c")
                    .SelectMany(t => t.GetMethods(BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static | BindingFlags.DeclaredOnly))];
            if (r.guards.Any(m => CpHookOwnership.HasForeign(m, Owner))) return null;
            var l = Expression.Parameter(lex); var c = Expression.Parameter(context); var p = Expression.Parameter(path);
            var cast = Expression.Convert(l, token);
            var append = typeof(ScoPartPlan).GetMethod(nameof(ScoPartPlan.AppendPath), BindingFlags.Static | BindingFlags.NonPublic)!;
            var nestedPath = Expression.New(pathCtor, Expression.Call(append, Expression.Property(p, segments), Expression.Property(cast, name)));
            var nested = Expression.Condition(Expression.AndAlso(Expression.TypeIs(l, token), Expression.Call(cast, has)),
                Expression.New(r.target, Expression.Convert(Expression.Property(Expression.Property(cast, args), children), enumerable),
                    c, nestedPath),
                Expression.Constant(null, text));
            r.factory = Expression.Lambda(typeof(Func<,,,>).MakeGenericType(lex, context, path, part),
                Expression.New(partCtor, l, nested), l, c, p).Compile();
            r.arguments = [lex, context, path, part];
            active = r;
            r.harmony.Patch(r.target, transpiler: new HarmonyMethod(typeof(ScoPartRuntime), nameof(Transpiler)));
            if (r.reason != "installed") { r.Stop(); return null; }
            return r;
        }
        catch { r.Stop(); return null; }
    }

    internal bool Qualify(CpHookOwnership.Snapshot snapshot) =>
        reason == "installed" && !snapshot.AnyForeign(guards, Owner);

    private static IEnumerable<CodeInstruction> Transpiler(IEnumerable<CodeInstruction> instructions, ILGenerator generator)
    {
        var original = instructions.ToList(); var r = active;
        if (r?.field == null || r.arguments == null) return original;
        var candidate = original.Select(i => new CodeInstruction(i)).ToList();
        var helper = typeof(ScoPartRuntime).GetMethod(nameof(Build), BindingFlags.Static | BindingFlags.NonPublic)!
            .MakeGenericMethod(r.arguments);
        if (!CpEvaluationTransforms.PatchPartConstruction(candidate, generator, r.field, helper))
        { r.reason = "IL mismatch"; return original; }
        r.reason = "installed"; return candidate;
    }

    private static TPart[]? Build<TLex, TContext, TPath, TPart>(IEnumerable<TLex> source, TContext context, TPath path)
    {
        var r = active;
        if (r == null || !CpIncludeRuntime.PartConstructionScope ||
            r.factory is not Func<TLex, TContext, TPath, TPart> make || source == null)
        { if (r != null) Interlocked.Increment(ref r.native); return null; }
        Interlocked.Increment(ref r.calls);
        // No catch/retry after observing source or invoking a constructor.
        // Native failures propagate once, just as in the original pipeline.
        return ScoPartPlan.Build(source, context, path, make);
    }

    internal object Report() => new { reason, calls, native };
    internal void Stop()
    {
        if (active == this) active = null;
        if (target != null) try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}
