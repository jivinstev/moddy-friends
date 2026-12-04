package moddyfriends;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** The bundle: the committed ones validate, the schema refuses what it should, fetching finds the right file. */
public class BundleTest extends T.Fixture {
    World w;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        w = new World(tmp);
    }

    public void testEveryCommittedBundleValidatesAndIsCanonical() throws Exception {
        Bundle.Store s = Bundle.folder(T.root().resolve("bundles"));
        T.check(!s.ids().isEmpty(), "bundles committed");
        for (String id : s.ids()) {
            Map<String, Object> b = Bundle.loadLocal(id, s);
            T.eq(Files.readString(T.root().resolve("bundles").resolve(id + ".json"), StandardCharsets.UTF_8).replace("\r\n", "\n"),
                    Bundle.dumps(b), id);
            T.check(Bundle.supports(b, "1.21.8"), "1.21.8 in " + id);
        }
        Map<String, Object> newest = Bundle.newestLocal(s);
        T.eq(Bundle.summarize(newest), newest.get("summary"));
        T.check(s.ids().contains("2026-12-02.1"), "old bundles stay: invitations naming them must keep working");
    }

    /** The jar carries the same bundles as the repository (what the build put in it, when run from the build). */
    public void testTheBuiltInBundlesAreTheRepositorys() throws Exception {
        Bundle.Store in = Bundle.builtIn(), repo = Bundle.folder(T.root().resolve("bundles"));
        if (in.ids().isEmpty()) throw new T.Skip("not run from the build's classes");
        T.eq(repo.ids(), in.ids());
        for (String id : repo.ids()) T.eq(repo.read(id), in.read(id));
    }

    void bad(Consumer<Map<String, Object>> change, String words) {
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) Json.copy(w.bundle);
        change.accept(b);
        T.raises(Refuse.BadBundle.class, words, () -> Bundle.validate(b));
    }

    static Map<String, Object> v(Map<String, Object> b) {
        return Bundle.version(b, "1.21.8");
    }

    static Map<String, Object> m(Object o) {
        return Json.map(o);
    }

    public void testTheFixtureValidates() {
        Bundle.validate(Json.copy(w.bundle));
    }

    public void testRefusals() {
        bad(b -> b.put("schema", 2L), "schema");
        bad(b -> b.put("id", "2026-12-02"), "id");
        bad(b -> m(m(v(b).get("mods")).get("e4all")).put("url", "https://example.invalid/e.jar"), "cdn.modrinth.com");
        bad(b -> m(m(v(b).get("mods")).get("e4all")).put("sha512", "ab"), "sha512");
        bad(b -> m(m(v(b).get("mods")).get("e4all")).put("channel", "alpha"), "channel");
        bad(b -> m(m(v(b).get("mods")).get("e4all")).put("filename", "../x.jar"), "filename");
        bad(b -> m(v(b).get("mods")).remove("voicechat"), "no pin for voicechat");
        bad(b -> m(v(b).get("mods")).put("moddyfriends", m(v(b).get("mods")).get("e4all")), "disabled slot");
        bad(b -> m(m(b.get("mods")).get("voicechat")).put("enabled", false), "missing or disabled");
        bad(b -> m(m(b.get("mods")).get("e4all")).put("enabled", false), "not exactly one transport");
        bad(b -> m(b.get("mods")).put("essential", Json.obj("name", "Essential", "modrinth", "essential")), "not exactly one transport");
        bad(b -> m(m(b.get("mods")).get("moddyfriends")).put("enabled", true), "no pin for moddyfriends");   // enabled needs a pin per version
        bad(b -> m(m(b.get("mods")).get("moddyfriends")).put("github", "someone/else"), "this installer's repository");
        bad(b -> m(m(b.get("mods")).get("moddyfriends")).put("modrinth", "x"), "not one provider");
        bad(b -> m(m(b.get("mods")).get("automodpack")).put("why", 3L), "why is not text");
        bad(b -> m(b.get("repositories")).put("moddy", "someone/else"), "trusts");
        bad(b -> {
            Map<String, Object> r = m(m(v(b).get("moddy")).get("release"));
            r.put("url", ((String) r.get("url")).replace("jivinstev/ModdyTheWishWatch", "jivinstev/Moddy-Worlds"));
        }, "release asset");
        bad(b -> m(m(v(b).get("moddy")).get("release")).put("asset", "other.jar"), "tag and asset");
        bad(b -> m(m(v(b).get("moddy")).get("release")).put("sha256", "0".repeat(63)), "sha256");
        bad(b -> m(v(b).get("moddy")).remove("unknown"), "release, prerelease and unknown");
        bad(b -> m(m(v(b).get("moddy")).get("release")).put("sha256_source", "guessed"), "sha256_source");
        bad(b -> m(v(b).get("worlds")).put("moon", Json.obj("release", null, "prerelease", null, "unknown", null)), "unknown world");
        bad(b -> v(b).put("neoforge", "latest"), "NeoForge");
        bad(b -> m(m(v(b).get("moddy")).get("release")).put("url",
                "https://github.com/jivinstev/ModdyTheWishWatch/releases/download/x/y.jar?z"), "release asset");
    }

    public void testUnsupportedAndSummary() {
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) Json.copy(w.bundle);
        b.put("summary", Bundle.summarize(b));
        Bundle.validate(b);
        T.eq(Json.obj("supported", "1.21.1, 1.21.8, 26.3", "unsupported", Json.obj("no AutoModpack 5.0.0-rc.7 build for NeoForge", List.of("1.21.9"),
                "no e4all build for NeoForge; no AutoModpack 5.0.0-rc.7 build for NeoForge", List.of("1.21.3")), "without_moddy", List.of("1.21.1")), b.get("summary"));
        bad(x -> {
            Map<String, Object> s = Bundle.summarize(x);
            s.put("supported", "1.21.1");
            x.put("summary", s);
        }, "summary: does not match");
        bad(x -> m(x.get("unsupported")).put("1.21.8", "no e4all build for NeoForge"), "one the bundle supports");
        bad(x -> m(x.get("unsupported")).put("1.21.9", "see https://example.invalid/"), "short plain sentence");
        bad(x -> x.put("unsupported", List.of("1.21.9")), "unsupported: not an object");
    }

    public void testDumpsIsDeterministic() {
        T.eq(Bundle.dumps(w.bundle), Bundle.dumps(Json.map(Json.parse(Bundle.dumps(w.bundle)))));
    }

    public void testFetchLocalThenRelease() {
        T.eq("2026-12-02.1", Bundle.fetch("2026-12-02.1", w, w.store()).get("id"));
        T.raises(Refuse.BadBundle.class, "not a bundle id", () -> Bundle.fetch("../../etc/passwd", w, w.store()));
        @SuppressWarnings("unchecked")
        Map<String, Object> other = (Map<String, Object>) Json.copy(w.bundle);
        other.put("id", "2026-12-03.1");
        String url = "https://github.com/" + Bundle.FRIENDS_REPO + "/releases/download/friends-v1/bundle-2026-12-03.1.json";
        w.blobs.put(url, Bundle.dumps(other).getBytes(StandardCharsets.UTF_8));
        w.releases.add(Json.obj("tag_name", "friends-v1", "assets", List.of(Json.obj("name", "bundle-2026-12-03.1.json",
                "browser_download_url", url))));
        T.eq("2026-12-03.1", Bundle.fetch("2026-12-03.1", w, w.store()).get("id"));
        T.raises(Refuse.BadBundle.class, "not published", () -> Bundle.fetch("2026-12-04.1", w, w.store()));
        w.blobs.put(url, Bundle.dumps(w.bundle).getBytes(StandardCharsets.UTF_8));          // says 2026-12-02.1
        T.raises(Refuse.BadBundle.class, "asked for 2026-12-03.1", () -> Bundle.fetch("2026-12-03.1", w, w.store()));
    }

    public void testAReleaseAssetOfAnotherRepositoryIsNotRead() {
        String url = "https://github.com/someone/else/releases/download/v1/bundle-2026-12-03.1.json";
        w.releases.add(Json.obj("assets", List.of(Json.obj("name", "bundle-2026-12-03.1.json", "browser_download_url", url))));
        T.raises(Refuse.BadBundle.class, "not published", () -> Bundle.fetch("2026-12-03.1", w, w.store()));
        T.check(!w.calls.contains(url), "never downloaded");
    }

    public void testNewestLocalOrdersByDateThenNumber() throws Exception {
        for (String id : List.of("2026-12-02.2", "2026-12-02.10", "2026-11-30.99")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> o = (Map<String, Object>) Json.copy(w.bundle);
            o.put("id", id);
            Files.writeString(w.bundleDir.resolve(id + ".json"), Bundle.dumps(o));
        }
        Files.writeString(w.bundleDir.resolve("notes.json"), "{}");
        T.eq(List.of("2026-11-30.99", "2026-12-02.1", "2026-12-02.2", "2026-12-02.10"), w.store().ids());
        T.eq("2026-12-02.10", Bundle.newestLocal(w.store()).get("id"));
        T.raises(Refuse.BadBundle.class, "no bundle in", () -> Bundle.newestLocal(Bundle.folder(tmp.resolve("none"))));
        Path p = w.bundleDir.resolve("2026-12-02.2.json");
        Files.writeString(p, "{not json");
        T.raises(Refuse.BadBundle.class, "not JSON", () -> Bundle.loadLocal("2026-12-02.2", w.store()));
    }
}
