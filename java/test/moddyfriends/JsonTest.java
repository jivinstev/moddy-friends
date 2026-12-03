package moddyfriends;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** The JSON reader and writer: strict reading, and Python's exact bytes when writing. */
public class JsonTest {
    public void testValues() {
        Map<String, Object> m = Json.map(Json.parse(" {\"a\": [1, -2, 3.5, 1e2, true, false, null, \"x\\u00e9\\n\"], \"b\": {}} "));
        List<Object> a = Json.list(m.get("a"));
        T.eq(8, a.size());
        T.eq(1L, a.get(0));
        T.eq(-2L, a.get(1));
        T.eq(3.5, a.get(2));
        T.eq(100.0, a.get(3));
        T.eq(true, a.get(4));
        T.eq(null, a.get(6));
        T.eq("x\u00e9\n", a.get(7));
        T.eq(Map.of(), m.get("b"));
        T.eq(new java.math.BigInteger("123456789012345678901234567890"), Json.parse("123456789012345678901234567890"));
    }

    public void testStrictness() {
        for (String bad : new String[]{"", "{", "[1,]", "{\"a\":1,}", "{'a':1}", "01", "1.", ".5", "\"a\nb\"", "\"\\x\"", "[1] 2",
                "tru", "\"\\u12\"", "{\"a\" 1}", "\ufeff{}", "+1", "--1"})
            T.raises(Json.JsonError.class, null, () -> Json.parse(bad));
        T.check(Double.isNaN((Double) Json.parse("NaN")), "NaN, as Python reads it");
        T.eq(Double.NEGATIVE_INFINITY, Json.parse("-Infinity"));
        T.raises(Json.JsonError.class, null, () -> Json.parse("[".repeat(2000) + "]".repeat(2000)));
        Json.parse("[".repeat(150) + "]".repeat(150));
    }

    public void testDuplicateKeys() {
        Map<String, Object> m = Json.map(Json.parse("{\"a\":1,\"b\":2,\"a\":3}"));
        T.eq(List.of("a", "b"), new ArrayList<>(m.keySet()));
        T.eq(3L, m.get("a"));
        Json.JsonError e = (Json.JsonError) catchIt(() -> Json.parse("{\"v\":1,\"v\":1}", true));
        T.check(e.duplicate && e.key.equals("v"), "the duplicate key is named");
        catchIt(() -> Json.parse("{\"x\":{\"k\":1,\"k\":2}}", true));
    }

    static Throwable catchIt(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            return t;
        }
        throw new AssertionError("nothing thrown");
    }

    public void testPythonsForm() {
        Map<String, Object> m = Json.obj("z", 1L, "a", List.of(), "m", Json.obj(), "s", "caf\u00e9 \u007f \"q\" \\ \t \u0001 \ud83d\ude00",
                "l", List.of(1L, "x", Json.obj("k", null)), "f", 2.5, "g", 3.0, "t", true);
        T.eq("{\n  \"a\": [],\n  \"f\": 2.5,\n  \"g\": 3.0,\n  \"l\": [\n    1,\n    \"x\",\n    {\n      \"k\": null\n    }\n  ],\n"
                + "  \"m\": {},\n  \"s\": \"caf\\u00e9 \\u007f \\\"q\\\" \\\\ \\t \\u0001 \\ud83d\\ude00\",\n  \"t\": true,\n  \"z\": 1\n}",
                Json.pretty(m));
        T.eq("{\"z\":1,\"s\":\"caf\u00e9 \u007f \\\"q\\\" \\\\ \\t \\u0001 \ud83d\ude00\"}", Json.compact(Json.obj("z", 1L, "s", m.get("s"))));
    }

    /** The committed bundles are written by Python's json.dumps; reading and rewriting them gives the same bytes. */
    public void testCommittedBundlesRoundTripByteForByte() throws Exception {
        Path dir = T.root().resolve("bundles");
        int n = 0;
        try (var s = Files.list(dir)) {
            for (Path p : s.sorted().toList()) {
                String text = Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");    // core.autocrlf
                T.eq(text, Json.pretty(Json.parse(text)) + "\n", p.toString());
                n++;
            }
        }
        T.check(n >= 2, "bundles found");
    }

    /** Python reads what this writes as the same value, and writes it back as the same bytes (random documents). */
    public void testPythonAgreesOnRandomDocuments() throws Exception {
        T.python();
        Random rnd = new Random(7);
        List<Object> docs = new ArrayList<>();
        for (int k = 0; k < 300; k++) docs.add(random(rnd, 0));
        StringBuilder in = new StringBuilder();
        for (Object d : docs) in.append(Json.compact(d).replace("\n", "\\n")).append('\n');
        Object[] r = T.py(in.toString(), "-c", "import sys, json\nfor line in sys.stdin.read().splitlines():\n"
                + "    v = json.loads(line)\n    print(json.dumps(json.dumps(v, indent=2, sort_keys=True)))\n"
                + "    print(json.dumps(json.dumps(v, separators=(',', ':'), ensure_ascii=False)))\n");
        T.eq(0, r[0], (String) r[1]);
        String[] lines = ((String) r[1]).split("\n");
        for (int k = 0; k < docs.size(); k++) {
            T.eq(Json.parse(lines[2 * k]), Json.pretty(docs.get(k)), "pretty #" + k);
            T.eq(Json.parse(lines[2 * k + 1]), Json.compact(docs.get(k)), "compact #" + k);
        }
    }

    static Object random(Random r, int depth) {
        int kind = r.nextInt(depth > 3 ? 5 : 7);
        switch (kind) {
            case 0: return null;
            case 1: return r.nextBoolean();
            case 2: return (long) r.nextInt(2000) - 1000;
            case 3: return r.nextInt(8) / 4.0 + r.nextInt(100);
            case 4: {
                StringBuilder b = new StringBuilder();
                String pool = "ab\"\\\n\t\u0001\u007f\u00e9\u4e2d\ud83d\ude00 /";
                for (int k = r.nextInt(6); k > 0; k--) {
                    int at = r.nextInt(pool.length());
                    if (Character.isHighSurrogate(pool.charAt(at))) b.append(pool, at, at + 2);
                    else if (Character.isLowSurrogate(pool.charAt(at))) b.append('x');
                    else b.append(pool.charAt(at));
                }
                return b.toString();
            }
            case 5: {
                List<Object> l = new ArrayList<>();
                for (int k = r.nextInt(4); k > 0; k--) l.add(random(r, depth + 1));
                return l;
            }
            default: {
                Map<String, Object> m = Json.obj();
                for (int k = r.nextInt(4); k > 0; k--) m.put("k" + r.nextInt(30) + (r.nextBoolean() ? "\u00e9" : ""), random(r, depth + 1));
                return m;
            }
        }
    }
}
