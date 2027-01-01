using System.Reflection;
using System.Reflection.Emit;

namespace CinderboxConsoleBridge;

// The game DLL is not part of the mod or the PR build. Generate a tiny real
// IClickableMenu subclass from the game's loaded ABI, not a fake game assembly.
internal static class NativeMenuFactory
{
    internal static Type Build(Type menu, Type spriteBatch, Type keys, Type buttons, Type rectangle)
    {
        var types = new[] { typeof(int), typeof(int), typeof(int), typeof(int), typeof(bool) };
        var ctor = menu.GetConstructor(BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance, null, types, null);
        if (ctor == null || !(ctor.IsPublic || ctor.IsFamily || ctor.IsFamilyOrAssembly))
            throw new MissingMethodException("menu constructor");
        var assembly = AssemblyBuilder.DefineDynamicAssembly(new AssemblyName("CinderboxConsoleBridge.NativeMenu"), AssemblyBuilderAccess.Run);
        var type = assembly.DefineDynamicModule("NativeMenu").DefineType("CinderboxNativeConsoleMenu", TypeAttributes.Public | TypeAttributes.Sealed, menu);
        var callbackType = typeof(Action<string, object[]>);
        var callback = type.DefineField("callback", callbackType, FieldAttributes.Private | FieldAttributes.InitOnly);
        var constructor = type.DefineConstructor(MethodAttributes.Public, CallingConventions.Standard, [callbackType, typeof(int), typeof(int), typeof(int), typeof(int)]);
        var il = constructor.GetILGenerator();
        il.Emit(OpCodes.Ldarg_0);
        for (int i = 2; i <= 5; i++) il.Emit(OpCodes.Ldarg, i);
        il.Emit(OpCodes.Ldc_I4_0);
        il.Emit(OpCodes.Call, ctor);
        il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Stfld, callback); il.Emit(OpCodes.Ret);

        void Forward(string name, Type[] args, bool required = true)
        {
            var original = menu.GetMethod(name, BindingFlags.Public | BindingFlags.Instance, null, args, null);
            if (original == null || !original.IsVirtual || original.IsFinal || original.ReturnType != typeof(void))
            {
                if (required) throw new MissingMethodException(name);
                return;
            }
            var method = type.DefineMethod(name, MethodAttributes.Public | MethodAttributes.Virtual | MethodAttributes.HideBySig, typeof(void), args);
            var body = method.GetILGenerator();
            body.Emit(OpCodes.Ldarg_0); body.Emit(OpCodes.Ldfld, callback);
            body.Emit(OpCodes.Ldstr, name); body.Emit(OpCodes.Ldc_I4, args.Length); body.Emit(OpCodes.Newarr, typeof(object));
            for (int i = 0; i < args.Length; i++)
            {
                body.Emit(OpCodes.Dup); body.Emit(OpCodes.Ldc_I4, i); body.Emit(OpCodes.Ldarg, i + 1);
                if (args[i].IsValueType) body.Emit(OpCodes.Box, args[i]);
                body.Emit(OpCodes.Stelem_Ref);
            }
            body.Emit(OpCodes.Callvirt, callbackType.GetMethod("Invoke")!); body.Emit(OpCodes.Ret);
            type.DefineMethodOverride(method, original);
        }
        Forward("draw", [spriteBatch]);
        Forward("receiveLeftClick", [typeof(int), typeof(int), typeof(bool)]);
        Forward("receiveKeyPress", [keys]);
        Forward("receiveGamePadButton", [buttons]);
        Forward("receiveScrollWheelAction", [typeof(int)]);
        Forward("gameWindowSizeChanged", [rectangle, rectangle]);
        Forward("leftClickHeld", [typeof(int), typeof(int)], false);
        Forward("releaseLeftClick", [typeof(int), typeof(int)], false);
        Forward("receiveRightClick", [typeof(int), typeof(int), typeof(bool)], false);
        Forward("performHoverAction", [typeof(int), typeof(int)], false);
        return type.CreateType()!;
    }
}
