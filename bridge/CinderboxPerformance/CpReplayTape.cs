using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// Immutable scalar/event sequence. No JToken, mutable byte array or model can
// escape via the reader, including converters that obtain raw JToken values.
internal sealed class CpReplayTape
{
    private readonly record struct Event(JsonToken Kind, object? Value);
    private readonly Event[] events;
    internal long EstimatedBytes { get; }
    private CpReplayTape(Event[] events, long bytes) { this.events = events; EstimatedBytes = bytes; }

    internal static CpReplayTape? Create(JToken root, long budget)
    {
        if (root is not JObject || budget < 512) return null;
        try
        {
            List<Event> result = new();
            long cost = 512;
            void Add(JsonToken kind, object? value = null)
            {
                cost += 64 + (value is string s ? 2L * s.Length : 0);
                if (cost > budget || result.Count >= 400_000) throw new InvalidDataException("tape budget");
                result.Add(new(kind, value));
            }
            void Walk(JToken node, int depth)
            {
                if (depth > 64) throw new InvalidDataException("tape depth");
                switch (node)
                {
                    case JObject obj:
                        Add(JsonToken.StartObject);
                        foreach (var p in obj.Properties()) { Add(JsonToken.PropertyName, p.Name); Walk(p.Value, depth + 1); }
                        Add(JsonToken.EndObject); break;
                    case JArray array:
                        Add(JsonToken.StartArray);
                        foreach (var item in array) Walk(item, depth + 1);
                        Add(JsonToken.EndArray); break;
                    case JValue { Type: JTokenType.String, Value: string str }: Add(JsonToken.String, str); break;
                    case JValue { Type: JTokenType.Integer, Value: long number }: Add(JsonToken.Integer, number); break;
                    case JValue { Type: JTokenType.Float, Value: double number } when double.IsFinite(number): Add(JsonToken.Float, number); break;
                    case JValue { Type: JTokenType.Boolean, Value: bool flag }: Add(JsonToken.Boolean, flag); break;
                    case JValue { Type: JTokenType.Null }: Add(JsonToken.Null); break;
                    default: throw new InvalidDataException("unsupported tape token");
                }
            }
            Walk(root, 0);
            return new(result.ToArray(), cost);
        }
        catch (InvalidDataException) { return null; }
    }

    internal JsonReader OpenReader() => new Reader(events);
    private sealed class Reader(Event[] events) : JsonReader
    {
        private int index = -1;
        public override bool Read()
        {
            if (CurrentState == State.Closed) return false;
            if (index < events.Length) index++;
            if (index >= events.Length) { SetToken(JsonToken.None); return false; }
            var item = events[index];
            SetToken(item.Kind, item.Value);
            return true;
        }
        public override string? ReadAsString()
        {
            string? result = base.ReadAsString();
            // Match the qualified CP10 reader, not CLR Boolean.ToString().
            if (index >= 0 && index < events.Length && events[index] is { Kind: JsonToken.Boolean, Value: bool flag })
            {
                result = flag ? "true" : "false";
                SetToken(JsonToken.String, result, false);
            }
            return result;
        }
    }
}
