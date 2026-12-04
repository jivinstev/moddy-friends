package moddyfriends;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Invitation format v1: every rule of docs/DECISIONS.md (tests/test_invite.py's cases), and the Python tool's answers. */
public class InviteTest extends T.Fixture {
    static final Map<String, Object> GOOD = Json.obj("v", 1L, "host", Json.obj("name", "ExamplePlayer", "uuid", World.UUID),
            "mc", "1.21.8", "neo", "21.8.57", "bundle", "2026-12-02.1", "moddy", "1.0.17", "worlds", List.of("isle"));
    static final Object DROP = new Object();

    static String raw(Object d) {
        return rawText(Json.compact(d));
    }

    static String rawText(String t) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(t.getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, Object> mod(Object... kv) {
        @SuppressWarnings("unchecked")
        Map<String, Object> d = (Map<String, Object>) Json.copy(GOOD);
        for (int k = 0; k < kv.length; k += 2) {
            if (kv[k + 1] == DROP) d.remove((String) kv[k]);
            else d.put((String) kv[k], kv[k + 1]);
        }
        return d;
    }

    static void refused(String code, String words) {
        T.raises(Refuse.BadInvite.class, words, () -> Invite.decode(code));
    }

    static Map<String, Object> host(Object name, Object uuid) {
        return Json.obj("name", name, "uuid", uuid);
    }

    public void testTheDocumentedExampleRoundTrips() {
        T.eq(GOOD, Invite.decode(raw(GOOD)).toMap());
        Invite.Invitation inv = Invite.decode(raw(GOOD));
        T.eq(inv, Invite.decode(Invite.encode(inv)));
        T.notContains(Invite.encode(inv), "=");
        T.eq(raw(GOOD), Invite.encode(inv));        // the same bytes as Python's encode
    }

    public void testTheLinkAndTheCodeAreTheSameInvitation() {
        String code = raw(GOOD);
        T.eq("https://www.moddythewishwatch.com/friends/join#i=" + code, Invite.link(code));
        T.eq(GOOD, Invite.decode(Invite.link(code)).toMap());
        T.eq(GOOD, Invite.decode("  " + code + "\n").toMap());
    }

    public void testUnknownFieldsAreIgnored() {
        T.eq(GOOD, Invite.decode(raw(mod("colour", "red", "url", "https://example.invalid"))).toMap());
    }

    public void testVMustBe1Or2() {
        for (Object v : Arrays.asList(3L, 0L, "1", "2", 1.0, 2.0, true, null, List.of(1L)))
            refused(raw(mod("v", v)), "this invitation needs a newer installer");
        refused(raw(mod("v", DROP)), "not an invitation");
    }

    public void testHostName() {
        for (Object n : Arrays.asList("ab", "a".repeat(17), "has space", "na\u00efve", "dash-name", "", null, 7L))
            refused(raw(mod("host", host(n, World.UUID))), "Java Edition name");
        for (String n : List.of("abc", "A_b_9", "x".repeat(16)))
            T.eq(n, Invite.decode(raw(mod("host", host(n, World.UUID)))).hostName);
        refused(raw(mod("host", "ExamplePlayer")), "names no host");
        refused(raw(mod("host", DROP)), "names no host");
    }

    public void testHostUuid() {
        for (Object u : Arrays.asList(World.UUID.toUpperCase(), World.UUID.substring(1), World.UUID + "0",
                "01234567-89ab-cdef-0123-456789abcdef", "g".repeat(32), null))
            refused(raw(mod("host", host("abc", u))), "Java account id");
    }

    public void testNeo() {
        for (String n : List.of("21.8.57", "21.8.57-beta", "0.0.0", "26.3.0.117", "26.3.0.61-beta", "26.1.2.130"))
            T.eq(n, Invite.decode(raw(mod("neo", n))).neo);
        for (Object n : Arrays.asList("21.8", "21.8.57-alpha", "21.8.57beta", "v21.8.57", "21.8.57\n", "26.3.0.1.2", "26.3.0.", null, 21L))
            refused(raw(mod("neo", n)), "NeoForge");
    }

    public void testBundleId() {
        for (Object b : Arrays.asList("2026-12-2.1", "2026-12-02", "2026-12-02.x", "../2026-12-02.1", "2026-12-02.1.json", null))
            refused(raw(mod("bundle", b)), "bundle id");
    }

    public void testModdy() {
        T.eq(null, Invite.decode(raw(mod("moddy", null, "worlds", List.of()))).moddy);
        for (Object m : Arrays.asList("1.0", "1.0.17-pre", "v1.0.17", 1L, "https://github.com/x"))
            refused(raw(mod("moddy", m)), "Moddy version");
        refused(raw(mod("moddy", DROP)), "whether Moddy");
    }

    public void testWorlds() {
        T.eq(List.of("isle", "arena"), Invite.decode(raw(mod("worlds", List.of("arena", "isle")))).worlds);
        T.eq(List.of(), Invite.decode(raw(mod("worlds", DROP))).worlds);
        refused(raw(mod("worlds", List.of("isle", "isle"))), "twice");
        refused(raw(mod("worlds", List.of("moon"))), "does not know");
        refused(raw(mod("worlds", "isle")), "list");
        refused(raw(mod("worlds", List.of(1L))), "list");
        refused(raw(mod("moddy", null, "worlds", List.of("isle"))), "without Moddy");
    }

    public void testMcIsAVersion() {
        for (Object m : Arrays.asList("", "1", "1.21.8; rm -rf /", "../../etc", null, 1.21))
            refused(raw(mod("mc", m)), "Minecraft version");
    }

    public void testLengthLimit() {
        String lng = raw(mod("padding", "x".repeat(900)));
        T.check(lng.length() > Invite.MAX_CODE_V1, "long");
        refused(lng, "at most 1024");
        String ok = raw(mod("padding", "x".repeat(500)));
        T.check(ok.length() <= Invite.MAX_CODE_V1, "short enough");
        Invite.decode(ok);
        T.eq(List.of("AAAAAAAA"), Invite.decode(raw(mod("v", 2L, "mods", List.of("AAAAAAAA"), "padding", "x".repeat(5000)))).mods);
        String huge = raw(mod("v", 2L, "mods", List.of("AAAAAAAA"), "padding", "x".repeat(6200)));
        T.check(huge.length() > Invite.MAX_CODE, "longer than 8192");
        refused(huge, "at most 8192");
    }

    /** tests/fixtures/invites.json: the codes both installers must answer the same (tests/test_invite.py reads it too). */
    public void testTheSharedFixtures() throws Exception {
        List<Object> cases = Json.list(Json.map(Json.parse(java.nio.file.Files.readString(
                T.root().resolve("tests/fixtures/invites.json")))).get("cases"));
        T.check(cases.size() >= 15, "the fixture file has its cases");
        for (Object co : cases) {
            Map<String, Object> c = Json.map(co);
            String code = (String) c.get("code");
            if (c.containsKey("refused")) {
                T.raises(Refuse.BadInvite.class, (String) c.get("refused"), () -> Invite.decode(code));
                continue;
            }
            Invite.Invitation inv = Invite.decode(code);
            T.eq(c.get("decoded"), inv.toMap(), (String) c.get("name"));
            if (Boolean.TRUE.equals(c.get("canonical"))) T.eq(code, Invite.encode(inv), (String) c.get("name"));
        }
    }

    public void testV2RoundTripsAndAHostWithoutModsGetsV1() {
        Invite.Invitation two = new Invite.Invitation("ExamplePlayer", World.UUID, "1.21.8", "21.8.57", "2026-12-02.1", "1.0.17",
                List.of("isle"), List.of("AANobbMI", "hmsBwSPX"));
        Invite.Invitation back = Invite.decode(Invite.encode(two));
        T.eq(2, back.version());
        T.eq(List.of("AANobbMI", "hmsBwSPX"), back.mods);
        T.eq(GOOD, Invite.decode(Invite.encode(new Invite.Invitation("ExamplePlayer", World.UUID, "1.21.8", "21.8.57",
                "2026-12-02.1", "1.0.17", List.of("isle"), List.of()))).toMap());
        T.raises(Refuse.BadInvite.class, "not in order", () -> Invite.encode(new Invite.Invitation("ExamplePlayer", World.UUID,
                "1.21.8", "21.8.57", "2026-12-02.1", "1.0.17", List.of(), List.of("hmsBwSPX", "AANobbMI"))));
        List<String> ids = new ArrayList<>();
        for (int n = 0; n < Invite.MAX_MODS; n++) ids.add(String.format("%08d", n));
        String big = Invite.encode(new Invite.Invitation("x".repeat(16), World.UUID, "1.21.8", "21.8.57", "2026-12-02.1", "1.0.17",
                List.of("isle", "arena"), ids));
        T.check(big.length() < Invite.MAX_CODE, "the largest v2 code fits");
    }

    public void testNotJsonNotObjectNotUtf8() {
        refused(rawText("[1, 2]"), "not an invitation");
        refused(rawText("nope"), "does not decode");
        refused(Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[]{(byte) 0xff, (byte) 0xfe, '{', '}'}), "does not decode");
        refused("", "no invitation");
        refused("abc!def", "characters");
        refused("a", "cut short");
        refused("abcde", "cut short");
    }

    public void testDuplicateKeysAreRefused() {
        refused(rawText("{\"v\":1,\"v\":1}"), "the invitation names 'v' twice");
    }

    public void testEncodeRefusesWhatDecodeRefuses() {
        T.raises(Refuse.BadInvite.class, null, () -> Invite.encode(new Invite.Invitation("ExamplePlayer", World.UUID, "1.21.8",
                "26.3.0.117.1", "2026-12-02.1", "1.0.9", List.of())));
    }

    /** Thousands of mangled codes: Java and Python accept the same ones, refuse the rest with the same words. */
    public void testPythonGivesTheSameAnswerForEveryMangledCode() throws Exception {
        T.python();
        Random rnd = new Random(1234);
        String good = raw(GOOD);
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_=+/#%!. \n";
        List<String> cases = new ArrayList<>();
        for (int k = 0; k < 3000; k++) {
            int kind = rnd.nextInt(5);
            String s;
            if (kind == 0) {
                StringBuilder b = new StringBuilder();
                for (int n = rnd.nextInt(1200); n > 0; n--) b.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
                s = b.toString();
            } else if (kind == 1) {
                char[] c = good.toCharArray();
                for (int n = 1 + rnd.nextInt(5); n > 0; n--) c[rnd.nextInt(c.length)] = alphabet.charAt(rnd.nextInt(alphabet.length()));
                s = new String(c);
            } else if (kind == 2) s = good.substring(0, rnd.nextInt(good.length()));
            else if (kind == 3) {
                byte[] blob = new byte[rnd.nextInt(300)];
                rnd.nextBytes(blob);
                s = Base64.getUrlEncoder().withoutPadding().encodeToString(blob);
            } else {
                Map<String, Object> d = mod();
                Object[] values = {null, true, false, 0L, 1L, -1L, 2.5, "", "x", "1.21.8", List.of(), Json.obj(), List.of("isle"),
                        Json.obj("name", "abc"), "a".repeat(300), "21.8.57", "2026-12-02.1", host("abc", World.UUID)};
                String[] keys = {"v", "host", "mc", "neo", "bundle", "moddy", "worlds"};
                for (int n = 1 + rnd.nextInt(3); n > 0; n--) d.put(keys[rnd.nextInt(keys.length)], values[rnd.nextInt(values.length)]);
                s = raw(d);
            }
            cases.add(s);
        }
        StringBuilder in = new StringBuilder();
        for (String c : cases) in.append(Json.compact(c)).append('\n');
        Object[] r = T.py(in.toString(), "-c", "import sys, json\nsys.path.insert(0, '.')\nfrom moddy_friends import invite as V\n"
                + "for line in sys.stdin.read().splitlines():\n    try:\n        d = V.decode(json.loads(line))\n"
                + "        print(json.dumps(['ok', V.encode(d)]))\n    except V.BadInvite as e:\n        print(json.dumps(['no', str(e)]))\n");
        T.eq(0, r[0], (String) r[1]);
        String[] lines = ((String) r[1]).split("\n");
        T.eq(cases.size(), lines.length);
        int accepted = 0;
        for (int k = 0; k < cases.size(); k++) {
            List<Object> want = Json.list(Json.parse(lines[k]));
            List<Object> got;
            try {
                got = List.of("ok", Invite.encode(Invite.decode(cases.get(k))));
                accepted++;
            } catch (Refuse.BadInvite e) {
                got = List.of("no", e.getMessage());
            }
            T.eq(want, got, "case " + k + ": " + cases.get(k));
        }
        T.check(accepted > 10, "some mangled cases are still invitations (" + accepted + ")");
    }

    // ── against the bundle ────────────────────────────────────────────────────────────────────────────────────────

    World w;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        w = new World(tmp);
    }

    Invite.Invitation inv(Object... over) {
        return Invite.decode(w.code(over));
    }

    public void testAGoodInvitationPasses() {
        Invite.checkAgainstBundle(inv(), w.bundle);
        Invite.checkAgainstBundle(inv("moddy", "1.0.16"), w.bundle);
        Invite.checkAgainstBundle(inv("worlds", List.of("isle")), w.bundle);
        Invite.checkAgainstBundle(inv("mc", "1.21.1", "neo", "21.1.268", "moddy", null), w.bundle);
        Invite.checkAgainstBundle(inv("mc", "26.3", "neo", "26.3.0.117"), w.bundle);
    }

    public void testUnsupportedVersionsGiveTheBundlesReason() {
        T.raises(Refuse.BadInvite.class, "Minecraft 1.21.4 is not supported: not in this bundle",
                () -> Invite.checkAgainstBundle(inv("mc", "1.21.4", "neo", "21.4.161"), w.bundle));
        T.raises(Refuse.BadInvite.class, "Minecraft 1.21.9 is not supported: no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9. "
                + "Bundle 2026-12-02.1 covers 1.21.1, 1.21.8, 26.3",
                () -> Invite.checkAgainstBundle(inv("mc", "1.21.9", "neo", "21.9.16"), w.bundle));
        T.raises(Refuse.BadInvite.class, "1.21.3 is not supported: no e4all build for NeoForge; no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.3.",
                () -> Invite.checkAgainstBundle(inv("mc", "1.21.3", "neo", "21.3.95"), w.bundle));
        T.eq("Minecraft before 1.21.1 is not supported", Invite.whyUnsupported(w.bundle, "1.20.1"));
        T.contains(Invite.whyUnsupported(w.bundle, "27.1"), "not in this bundle");
    }

    public void testNeoModdyAndWorldsMustBeTheBundles() {
        T.raises(Refuse.BadInvite.class, "pins NeoForge 21.8.57", () -> Invite.checkAgainstBundle(inv("neo", "21.8.50"), w.bundle));
        T.raises(Refuse.BadInvite.class, "Moddy 1.0.12", () -> Invite.checkAgainstBundle(inv("moddy", "1.0.12"), w.bundle));
        T.raises(Refuse.BadInvite.class, "Moddy 1.0.9",
                () -> Invite.checkAgainstBundle(inv("mc", "1.21.1", "neo", "21.1.268"), w.bundle));
        T.raises(Refuse.BadInvite.class, "arena", () -> Invite.checkAgainstBundle(inv("worlds", List.of("arena")), w.bundle));
    }

    public void testAWorldNeedingANewerModdyIsRefused() {
        Map<String, Object> isle = Json.map(Json.map(Json.map(Json.map(Bundle.version(w.bundle, "1.21.8").get("worlds")).get("isle")).get("release")));
        isle.put("requires_core", "1.0.12");
        T.raises(Refuse.BadInvite.class, "needs Moddy 1.0.12 or newer, and this invitation has Moddy 1.0.9",
                () -> Invite.checkAgainstBundle(inv("worlds", List.of("isle")), w.bundle));
        Invite.checkAgainstBundle(inv("moddy", "1.0.16", "worlds", List.of("isle")), w.bundle);
        Invite.checkAgainstBundle(inv(), w.bundle);
        isle.put("requires_core", "1.0.9");
        Invite.checkAgainstBundle(inv("worlds", List.of("isle")), w.bundle);
    }
}
