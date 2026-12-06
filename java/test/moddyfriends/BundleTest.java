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

    /** F27: the jar carries no bundle; the installer reads the published one. */
    public void testTheJarCarriesNoBundle() {
        T.check(Bundle.class.getResource("/bundles/index.txt") == null, "no bundles/ in the classes");
        T.eq(null, new Core.Context().bundles);
    }

    /** F27: with no folder, the bundle to install from is current.json, downloaded from the rolling release. */
    public void testCurrentIsDownloadedAndChecked() throws Exception {
        T.eq("https://github.com/jivinstev/moddy-friends/releases/download/bundles/current.json", Bundle.CURRENT_URL);
        HttpNet.allowed(Bundle.CURRENT_URL);                                  // a host this installer trusts
        T.raises(Refuse.BadBundle.class, "Moddy Friends needs the internet", () -> Bundle.current(w));
        T.raises(Refuse.BadBundle.class, "needs the internet", () -> Core.loadBundle(w, null, null));
        w.blobs.put(Bundle.CURRENT_URL, Bundle.dumps(w.bundle).getBytes(StandardCharsets.UTF_8));
        T.eq("2026-12-02.1", Bundle.current(w).get("id"));
        T.eq("2026-12-02.1", Core.loadBundle(w, null, null).get("id"));
        T.check(!w.calls.contains("releases:" + Bundle.FRIENDS_REPO), "never the API");
        w.blobs.put(Bundle.CURRENT_URL, "{not json".getBytes(StandardCharsets.UTF_8));
        T.raises(Refuse.BadBundle.class, "not JSON", () -> Bundle.current(w));
        // a folder (the tests', --bundle-dir) is read instead, and the network is not asked
        w.calls.clear();
        T.eq("2026-12-02.1", Core.loadBundle(w, null, w.store()).get("id"));
        T.check(w.calls.isEmpty(), "a folder is read without the network");
    }

    /** F27: a bundle written for a newer installer is refused with words that say what to do. */
    public void testANewerSchemaSaysToDownloadTheNewestInstaller() {
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) Json.copy(w.bundle);
        b.put("schema", Bundle.SCHEMA + 1);
        b.put("something_new", "an installer of today does not know it");
        w.blobs.put(Bundle.CURRENT_URL, Bundle.dumps(b).getBytes(StandardCharsets.UTF_8));
        T.raises(Refuse.BadBundle.class, "download the newest Moddy Friends installer from www.moddythewishwatch.com/friends",
                () -> Bundle.current(w));
        T.raises(Refuse.BadBundle.class, "needs a newer installer", () -> Bundle.validate(b));
        b.put("schema", 0L);
        T.raises(Refuse.BadBundle.class, "schema 0, this installer reads 1", () -> Bundle.validate(b));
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
        bad(b -> renamed(m(m(v(b).get("moddy")).get("release")), "moddy-1.0.9.jar"), "asset is not named moddingfromamod-<version>");
        bad(b -> renamed(m(m(m(v(b).get("worlds")).get("isle")).get("release")), "isle-0.1.7.jar"), "asset is not named moddyisle-<version>");
        bad(b -> m(m(v(b).get("moddy")).get("release")).put("url",
                "https://github.com/jivinstev/ModdyTheWishWatch/releases/download/x/y.jar?z"), "release asset");
    }

    /** F29: the asset and its URL agree, but the jar is not named for its mod id. */
    static void renamed(Map<String, Object> pin, String to) {
        String u = (String) pin.get("url");
        pin.put("url", u.substring(0, u.lastIndexOf('/') + 1) + to);
        pin.put("asset", to);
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

    /** #22: Just Moddy's versions ({@code solo}) are their own key and agree with {@code versions} (test_bundle.py). */
    public void testSoloIsRecordedApartAndAgreesWithVersions() throws Exception {
        T.eq(List.of("1.21.8", "26.3"), new java.util.ArrayList<>(Bundle.soloVersions(w.bundle).keySet()));   // derived
        Map<String, Object> b = w.makeSolo();
        T.eq(List.of("1.21.8", "1.21.10", "26.3"), new java.util.ArrayList<>(Bundle.soloVersions(b).keySet()));
        T.check(Bundle.soloSupports(b, "1.21.10") && !Bundle.friendsSupports(b, "1.21.10"), "1.21.10 is Just Moddy only");
        T.check(!Bundle.soloSupports(b, "1.21.1"), "no Moddy release on 1.21.1");
        T.eq("26.3", Bundle.soloDefault(b));
        bad(x -> m(x.get("solo")).remove("26.3"), "solo: no entry for 26.3");
        bad(x -> m(m(x.get("solo")).get("1.21.8")).put("neoforge", "21.8.50"), "NeoForge is not versions.1.21.8's");
        bad(x -> m(m(x.get("solo")).get("1.21.8")).put("moddy", m(v(x).get("moddy")).get("prerelease")),
                "moddy is not versions.1.21.8.moddy.release");
        bad(x -> m(m(x.get("solo")).get("1.21.10")).put("moddy", null), "no Moddy release");
        bad(x -> m(m(x.get("solo")).get("1.21.10")).remove("neoforge_from"), "want neoforge, neoforge_from and moddy");
        bad(x -> m(m(x.get("solo")).get("1.21.10")).put("neoforge", "latest"), "no NeoForge version");
        bad(x -> {
            Map<String, Object> r = m(m(m(x.get("solo")).get("1.21.10")).get("moddy"));
            r.put("url", ((String) r.get("url")).replace("jivinstev/ModdyTheWishWatch", "someone/else"));
        }, "release asset");
        bad(x -> m(x.get("solo")).put("1.21.9", m(x.get("solo")).get("1.21.10")), "asset is not Moddy's jar for Minecraft 1.21.9");
        bad(x -> x.put("solo", List.of("1.21.10")), "solo: not an object");
    }

    /** #22: 2026-12-05.1 keeps 2026-12-04.2's Play with friends part exactly and adds Just Moddy. */
    public void testJustModdyComesWithTheInterimFriendsPinsKeptExactly() {
        Bundle.Store s = Bundle.folder(T.root().resolve("bundles"));
        Map<String, Object> old = Bundle.loadLocal("2026-12-04.2", s), b = Bundle.loadLocal("2026-12-05.1", s);
        for (String k : List.of("schema", "repositories", "mods", "versions", "unsupported", "interim", "summary"))
            T.eq(Bundle.dumps(Json.obj("x", old.get(k))), Bundle.dumps(Json.obj("x", b.get(k))), k);
        T.eq(List.of("1.21.8", "1.21.10", "1.21.11", "26.1.2", "26.2", "26.3"), new java.util.ArrayList<>(Bundle.soloVersions(b).keySet()));
        T.eq("1.21.8", Bundle.soloDefault(b));
        T.eq(List.of("1.21.8"), new java.util.ArrayList<>(Bundle.soloVersions(old).keySet()));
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

    /** F27: a named bundle comes from the rolling release by a plain download first; the API only when it is not there. */
    public void testFetchFromTheRollingReleaseFirst() {
        @SuppressWarnings("unchecked")
        Map<String, Object> other = (Map<String, Object>) Json.copy(w.bundle);
        other.put("id", "2026-12-07.3");
        w.blobs.put(Bundle.DOWNLOADS + "bundle-2026-12-07.3.json", Bundle.dumps(other).getBytes(StandardCharsets.UTF_8));
        T.eq("2026-12-07.3", Bundle.fetch("2026-12-07.3", w, null).get("id"));
        T.check(!w.calls.contains("releases:" + Bundle.FRIENDS_REPO), "never the API for a bundle on the rolling release");
        T.eq("2026-12-07.3", Bundle.fetch("2026-12-07.3", w, w.store()).get("id"));       // not in the folder: published
        T.raises(Refuse.BadBundle.class, "asked for 2026-12-08.1", () -> {
            w.blobs.put(Bundle.DOWNLOADS + "bundle-2026-12-08.1.json", Bundle.dumps(other).getBytes(StandardCharsets.UTF_8));
            Bundle.fetch("2026-12-08.1", w, null);
        });
        // not there: every release is asked (paged), and a bundle published with an old installer release is found
        String url = "https://github.com/" + Bundle.FRIENDS_REPO + "/releases/download/v0.4.1/bundle-2026-12-03.1.json";
        other.put("id", "2026-12-03.1");
        w.blobs.put(url, Bundle.dumps(other).getBytes(StandardCharsets.UTF_8));
        w.releases.add(Json.obj("tag_name", "v0.4.1", "assets", List.of(Json.obj("name", "bundle-2026-12-03.1.json",
                "browser_download_url", url))));
        T.eq("2026-12-03.1", Bundle.fetch("2026-12-03.1", w, null).get("id"));
    }

    /** Every release is read: the release list is paged to its end (100 a page), so a bundle id on any release is found. */
    public void testTheReleaseListIsReadToTheEnd() throws Exception {
        List<String> asked = new java.util.ArrayList<>();
        List<Object> got = Net.pagedReleases("o/r", path -> {
            asked.add(path);
            int page = Integer.parseInt(path.substring(path.lastIndexOf("page=") + 5));
            List<Object> l = new java.util.ArrayList<>();
            for (int k = 0; k < (page < 3 ? 100 : 7); k++) l.add(Json.obj("n", (long) k));
            return l;
        });
        T.eq(207, got.size());
        T.eq(3, asked.size());
    }

    /** No network at all: a named bundle that is in no folder is refused with the internet words. */
    public void testFetchWithNoNetworkSaysSo() {
        Net down = new Net() {
            public byte[] get(String url, long max, java.util.function.LongConsumer p) throws java.io.IOException {
                throw new java.io.IOException("unreachable");
            }

            public List<Object> githubReleases(String repo) throws java.io.IOException {
                throw new java.io.IOException("unreachable");
            }

            public Map<String, Object> mojangProfile(String name) {
                return null;
            }
        };
        T.raises(Refuse.BadBundle.class, "Moddy Friends needs the internet", () -> Bundle.fetch("2026-12-03.1", down, null));
        T.raises(Refuse.BadBundle.class, "Moddy Friends needs the internet", () -> Bundle.current(down));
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
