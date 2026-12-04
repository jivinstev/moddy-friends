package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;
import static moddyfriends.mod.core.TestMain.throwsOf;

import java.util.List;
import java.util.Map;

public class JsonTest {
    public void testValues() {
        Object v = Json.parse(" {\"a\": [1, -2.5, true, false, null, \"x\\u00e9\\n\"], \"b\": {}} ");
        Map<?, ?> m = (Map<?, ?>) v;
        eq(List.of(1L, -2.5, true, false), ((List<?>) m.get("a")).subList(0, 4));
        eq(null, ((List<?>) m.get("a")).get(4));
        eq("x\u00e9\n", ((List<?>) m.get("a")).get(5));
        eq(Map.of(), m.get("b"));
    }

    public void testStrict() {
        throwsOf(IllegalArgumentException.class, () -> Json.parse("{\"a\": 1,}"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("[1] x"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("\"\\q\""));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("01"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse(""));
    }

    public void testQuoteRoundTrip() {
        String s = "a\"b\\c\td\u0001é";
        eq(s, Json.parse(Json.quote(s)));
    }
}
