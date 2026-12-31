namespace CinderboxPerformance;

// Match the generated XML reader's native array growth/shrink rules exactly.
// The typed path avoids reflective array allocation; unusual arrays and types
// retain the BCL's allocation and copy semantics.
internal static class SvoTypedArrays
{
    internal static Array Grow<T>(Array? array, int index, Type element)
    {
        if (array == null) return element == typeof(T) ? new T[32] : Array.CreateInstance(element, 32);
        if (index < array.Length) return array;
        int length = unchecked(array.Length * 2);
        Array next = element == typeof(T) && length >= 0 ? new T[length] : Array.CreateInstance(element, length);
        Array.Copy(array, next, index);
        return next;
    }
    internal static Array? Shrink<T>(Array? array, int length, Type element, bool nullable)
    {
        if (array == null)
            return nullable ? null : element == typeof(T) ? new T[0] : Array.CreateInstance(element, 0);
        if (array.Length == length) return array;
        Array next = element == typeof(T) && length >= 0 ? new T[length] : Array.CreateInstance(element, length);
        Array.Copy(array, next, length);
        return next;
    }
}
