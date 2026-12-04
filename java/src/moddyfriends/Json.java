package moddyfriends;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A small, strict JSON reader and writer with the same answers as Python's {@code json} module, which the Python
 * installer uses: the state file and bundles must be byte for byte what {@code json.dumps(indent=2, sort_keys=True)}
 * writes, so either tool can read and rewrite the other's files.
 *
 * <p>Values: {@code Map<String,Object>} (a {@link LinkedHashMap}, in file order), {@code List<Object>}, {@code String},
 * {@code Long} (or {@code BigInteger} past a long), {@code Double}, {@code Boolean} and {@code null}. Like Python's reader
 * it accepts {@code NaN}, {@code Infinity} and {@code -Infinity}, refuses raw control characters in strings and anything
 * after the value, and refuses nesting deeper than 200 (Python stops near 1000; nothing this installer reads is past 6).
 */
public final class Json {
    private Json() {}

    /** A document that is not JSON (or, with duplicate keys refused, names a key twice). */
    public static final class JsonError extends RuntimeException {
        public final boolean duplicate;
        public final String key;

        JsonError(String msg) {
            this(msg, false, null);
        }

        JsonError(String msg, boolean duplicate, String key) {
            super(msg);
            this.duplicate = duplicate;
            this.key = key;
        }
    }

    public static final int MAX_DEPTH = 200;          // ours are 6 deep; a deeper document is refused, never a stack overflow

    public static Object parse(String text) {
        return parse(text, false);
    }

    /** @param rejectDuplicates refuse an object naming a key twice (the invitation's rule); else the last one wins */
    public static Object parse(String text, boolean rejectDuplicates) {
        Reader r = new Reader(text, rejectDuplicates);
        r.ws();
        Object v = r.value(0);
        r.ws();
        if (r.i != text.length()) throw new JsonError("extra data at " + r.i);
        return v;
    }

    private static final class Reader {
        final String s;
        final boolean noDupes;
        int i;

        Reader(String s, boolean noDupes) {
            this.s = s;
            this.noDupes = noDupes;
        }

        void ws() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
                else break;
            }
        }

        JsonError err(String what) {
            return new JsonError(what + " at " + i);
        }

        Object value(int depth) {
            if (depth > MAX_DEPTH) throw err("nested too deeply");
            if (i >= s.length()) throw err("expecting a value");
            char c = s.charAt(i);
            switch (c) {
                case '{': return object(depth + 1);
                case '[': return array(depth + 1);
                case '"': return string();
                case 't': return word("true", Boolean.TRUE);
                case 'f': return word("false", Boolean.FALSE);
                case 'n': return word("null", null);
                case 'N': return word("NaN", Double.NaN);
                case 'I': return word("Infinity", Double.POSITIVE_INFINITY);
                default:
                    if (c == '-' && s.startsWith("-Infinity", i)) {
                        i += 9;
                        return Double.NEGATIVE_INFINITY;
                    }
                    if (c == '-' || (c >= '0' && c <= '9')) return number();
                    throw err("expecting a value");
            }
        }

        Object word(String w, Object v) {
            if (!s.startsWith(w, i)) throw err("expecting a value");
            i += w.length();
            return v;
        }

        Object number() {
            int start = i;
            if (s.charAt(i) == '-') i++;
            if (i >= s.length()) throw err("expecting a value");
            if (s.charAt(i) == '0') i++;
            else if (s.charAt(i) >= '1' && s.charAt(i) <= '9') {
                while (i < s.length() && Character.isDigit(s.charAt(i)) && s.charAt(i) < 128) i++;
            } else throw err("expecting a value");
            boolean frac = false;
            if (i + 1 < s.length() && s.charAt(i) == '.' && isDigit(s.charAt(i + 1))) {
                frac = true;
                i++;
                while (i < s.length() && isDigit(s.charAt(i))) i++;
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                int save = i;
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                if (i < s.length() && isDigit(s.charAt(i))) {
                    frac = true;
                    while (i < s.length() && isDigit(s.charAt(i))) i++;
                } else i = save;          // Python: "1e" is the number 1 followed by junk
            }
            String t = s.substring(start, i);
            if (frac) return Double.parseDouble(t);
            BigInteger b = new BigInteger(t);
            return b.bitLength() < 64 ? (Object) b.longValue() : b;
        }

        static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        String string() {
            i++;                                   // the opening quote
            StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c < 0x20) throw err("invalid control character");
                if (c != '\\') {
                    b.append(c);
                    continue;
                }
                if (i >= s.length()) throw err("unterminated string");
                char e = s.charAt(i++);
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw err("invalid \\u escape");
                        int cp = 0;
                        for (int k = 0; k < 4; k++) {
                            int d = Character.digit(s.charAt(i + k), 16);
                            if (d < 0 || s.charAt(i + k) > 127) throw err("invalid \\u escape");
                            cp = cp * 16 + d;
                        }
                        i += 4;
                        b.append((char) cp);
                        break;
                    default: throw err("invalid escape");
                }
            }
        }

        Map<String, Object> object(int depth) {
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            ws();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return m;
            }
            while (true) {
                ws();
                if (i >= s.length() || s.charAt(i) != '"') throw err("expecting a property name in double quotes");
                String k = string();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') throw err("expecting ':'");
                i++;
                ws();
                Object v = value(depth);
                if (noDupes && m.containsKey(k)) throw new JsonError("duplicate key " + k, true, k);
                m.put(k, v);                       // like Python: the last value, at the key's first place
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    return m;
                }
                throw err("expecting ',' delimiter");
            }
        }

        List<Object> array(int depth) {
            i++;
            List<Object> l = new ArrayList<>();
            ws();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return l;
            }
            while (true) {
                ws();
                l.add(value(depth));
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    return l;
                }
                throw err("expecting ',' delimiter");
            }
        }
    }

    // ── writing ───────────────────────────────────────────────────────────────────────────────────────────────────

    /** {@code json.dumps(v, indent=2, sort_keys=True)}: the state file's and the bundle's form (no final newline). */
    public static String pretty(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 0, true, true, true);
        return b.toString();
    }

    /** {@code json.dumps(v, indent=2)}: keys in their own order (the launcher's profiles file). */
    public static String prettyInOrder(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 0, true, false, true);
        return b.toString();
    }

    /** {@code json.dumps(v, separators=(",", ":"), ensure_ascii=False)}: the invitation's form. */
    public static String compact(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, -1, false, false, false);
        return b.toString();
    }

    /** {@code json.dumps(v, sort_keys=True)}: one line, Python's default separators (", " and ": "), ASCII only. */
    public static String oneLine(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, -2, false, true, true);
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder b, Object v, int indent, boolean pretty, boolean sort, boolean ascii) {
        if (v == null) b.append("null");
        else if (v instanceof String) quote(b, (String) v, ascii);
        else if (v instanceof Boolean) b.append(((Boolean) v) ? "true" : "false");
        else if (v instanceof Long || v instanceof Integer || v instanceof BigInteger || v instanceof Short) b.append(v);
        else if (v instanceof Double || v instanceof Float) b.append(pyFloat(((Number) v).doubleValue()));
        else if (v instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) v;
            if (m.isEmpty()) {
                b.append("{}");
                return;
            }
            Map<String, Object> mm = sort ? new TreeMap<>(m) : m;
            b.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : mm.entrySet()) {
                if (!first) b.append(indent == -2 ? ", " : ",");
                if (pretty) newline(b, indent + 1);
                first = false;
                quote(b, e.getKey(), ascii);
                b.append(pretty || indent == -2 ? ": " : ":");
                write(b, e.getValue(), pretty ? indent + 1 : indent, pretty, sort, ascii);
            }
            if (pretty) newline(b, indent);
            b.append('}');
        } else if (v instanceof List) {
            List<Object> l = (List<Object>) v;
            if (l.isEmpty()) {
                b.append("[]");
                return;
            }
            b.append('[');
            boolean first = true;
            for (Object o : l) {
                if (!first) b.append(indent == -2 ? ", " : ",");
                if (pretty) newline(b, indent + 1);
                first = false;
                write(b, o, pretty ? indent + 1 : indent, pretty, sort, ascii);
            }
            if (pretty) newline(b, indent);
            b.append(']');
        } else throw new IllegalArgumentException("not a JSON value: " + v.getClass());
    }

    private static void newline(StringBuilder b, int indent) {
        b.append('\n');
        for (int k = 0; k < indent; k++) b.append("  ");
    }

    static String pyFloat(double d) {
        if (Double.isNaN(d)) return "NaN";
        if (Double.isInfinite(d)) return d > 0 ? "Infinity" : "-Infinity";
        if (d == Math.rint(d) && Math.abs(d) < 1e16) return String.format(java.util.Locale.ROOT, "%.1f", d);
        String s = Double.toString(d);
        return s.replace("E", "e+").replace("e+-", "e-");
    }

    private static void quote(StringBuilder b, String s, boolean ascii) {
        b.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20 || (ascii && c > 0x7e)) b.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }

    // ── reading values ────────────────────────────────────────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }

    public static String str(Object o) {
        return o instanceof String ? (String) o : null;
    }

    /** An integer (not a bool, not a float), or null. */
    public static Long integer(Object o) {
        return o instanceof Long ? (Long) o : null;
    }

    /** {@code d.get(k)} as a map, or an empty map (Python's {@code d.get(k) or {}}). */
    public static Map<String, Object> mapOrEmpty(Map<String, Object> d, String k) {
        Map<String, Object> m = d == null ? null : map(d.get(k));
        return m == null || m.isEmpty() ? new LinkedHashMap<>() : m;
    }

    /** Python truthiness: null, false, 0, "", [] and {} are false. */
    public static boolean truthy(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean) return (Boolean) o;
        if (o instanceof Long) return (Long) o != 0;
        if (o instanceof Double) return (Double) o != 0;
        if (o instanceof String) return !((String) o).isEmpty();
        if (o instanceof Map) return !((Map<?, ?>) o).isEmpty();
        if (o instanceof List) return !((List<?>) o).isEmpty();
        return true;
    }

    /** A deep copy (maps keep their order). */
    @SuppressWarnings("unchecked")
    public static Object copy(Object o) {
        if (o instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) m.put(e.getKey(), copy(e.getValue()));
            return m;
        }
        if (o instanceof List) {
            List<Object> l = new ArrayList<>();
            for (Object x : (List<Object>) o) l.add(copy(x));
            return l;
        }
        return o;
    }

    /** A map from alternating keys and values, in order. */
    public static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k < kv.length; k += 2) m.put((String) kv[k], kv[k + 1]);
        return m;
    }

    /** Python's repr() of a string, as its error messages show one ({@code 'v'}). */
    public static String repr(String s) {
        if (s == null) return "None";
        char q = s.indexOf('\'') >= 0 && s.indexOf('"') < 0 ? '"' : '\'';
        StringBuilder b = new StringBuilder().append(q);
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == q || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20 || c == 0x7f) b.append(String.format(java.util.Locale.ROOT, "\\x%02x", (int) c));
            else b.append(c);
        }
        return b.append(q).toString();
    }
}
