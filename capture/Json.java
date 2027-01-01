import java.util.*;

/** Just enough JSON for the capture tools. Escapes "<" so the result is safe inside a page. */
final class Json {
    static String write(Object o) {
        return switch (o) {
            case null -> "null";
            case Map<?, ?> m -> {
                StringJoiner j = new StringJoiner(",", "{", "}");
                m.forEach((k, v) -> j.add(write(k.toString()) + ":" + write(v)));
                yield j.toString();
            }
            case List<?> l -> {
                StringJoiner j = new StringJoiner(",", "[", "]");
                l.forEach(v -> j.add(write(v)));
                yield j.toString();
            }
            case Number n -> n.toString();
            case Boolean b -> b.toString();
            default -> "\"" + o.toString().replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("<", "\\u003c") + "\"";
        };
    }
}
