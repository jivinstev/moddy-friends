package moddyfriends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A mod from this repository's own GitHub releases (Moddy Friends) in an interim bundle (F21): the schema, and host,
 * join, repair, re-run and uninstall installing it like any other pinned jar. tests/test_github_mod.py is the same, for
 * the Python installer; InteropTest#testAnInterimHostOfOneToolIsRepairedByTheOther holds the two to one state file.
 */
public class GithubModTest extends Case {
    static final String NAME = "moddyfriends-0.1.0+mc1.21.8.jar";
    static final String URL = "https://github.com/" + Bundle.FRIENDS_REPO
            + "/releases/download/moddyfriends-0.1.0-mc1.21.8/moddyfriends-0.1.0%2Bmc1.21.8.jar";

    @Override
    public void setUp() throws Exception {
        super.setUp();
        w.makeInterim(true);
        Files.writeString(mc.resolve("launcher_profiles.json"), "{\"profiles\": {}, \"settings\": {}, \"version\": 3}");
    }

    void bad(Consumer<Map<String, Object>> change, String words) {
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) Json.copy(w.bundle);
        change.accept(b);
        T.raises(Refuse.BadBundle.class, words, () -> Bundle.validate(b));
    }

    static Map<String, Object> pin(Map<String, Object> b) {
        return Json.map(Json.map(Bundle.version(b, "1.21.8").get("mods")).get("moddyfriends"));
    }

    public void testTheInterimFixtureValidates() {
        Bundle.validate(Json.copy(w.bundle));
        T.eq(List.of("automodpack", "e4all", "moddyfriends", "voicechat"), Bundle.enabledMods(w.bundle));
        T.eq(List.of("1.21.1", "26.3"), Json.map(Bundle.summarize(w.bundle).get("unsupported"))
                .get("Moddy Friends is not released for this version yet"));
    }

    public void testRefusals() {
        bad(b -> b.remove("interim"), "not an interim one");
        bad(b -> b.put("interim", "<b>see</b>\nhere"), "interim: the reason");
        bad(b -> b.put("interim", true), "not an interim one");
        bad(b -> pin(b).put("prerelease", "yes"), "prerelease is not true/false");
        bad(b -> pin(b).put("prerelease", 1L), "prerelease is not true/false");
        bad(b -> pin(b).remove("tag"), "no tag");
        bad(b -> pin(b).put("url", URL.replace(Bundle.FRIENDS_REPO, Bundle.TRUSTED_REPOS.get(0))), "release asset of");
        bad(b -> pin(b).put("url", World.mrUrl(1, NAME)), "release asset of");
        bad(b -> pin(b).put("filename", "other.jar"), "tag and filename");
        bad(b -> pin(b).put("version_number", "0.2.0"), "the tag is not moddyfriends-<version_number>-mc1.21.8");
        bad(b -> pin(b).put("sha512", "ab"), "sha512");
        bad(b -> pin(b).put("size", true), "no size");
        bad(b -> Json.map(Bundle.version(b, "1.21.8").get("mods")).remove("moddyfriends"), "no pin for moddyfriends");
        bad(b -> Json.map(Json.map(b.get("mods")).get("moddyfriends")).put("github", "someone/else"), "this installer's repository");
    }

    public void testAFullReleaseNeedsNoInterim() {
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) Json.copy(w.bundle);
        pin(b).put("prerelease", false);
        b.remove("interim");
        Bundle.validate(b);
    }

    Map<String, Object> entry(Path d) throws Exception {
        for (Object o : Json.list(State.read(d).get("files"))) {
            Map<String, Object> f = Json.map(o);
            if ("moddyfriends".equals(f.get("key"))) return f;
        }
        throw new AssertionError("no moddyfriends entry");
    }

    public void testHostInstallsItChecksItRecordsItRepairsAndUninstallsIt() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        T.eq(0, cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"));
        T.check(Arrays.equals(w.friendsJar, Files.readAllBytes(d.resolve("mods").resolve(NAME))), "the pinned jar");
        T.check(w.calls.contains(URL), "downloaded from its release");
        T.contains(out(), "NOTE: Moddy Friends 0.1.0 is a pre-release: bundle 2026-12-02.1 is an interim one "
                + "(Moddy Friends 0.1.0 for 1.21.8 is a pre-release (F21)).");
        Map<String, Object> e = entry(d);
        T.eq(List.of(NAME, URL, Files2.hash(w.friendsJar, "sha512"), true), List.of(e.get("name"), e.get("url"), e.get("sha512"), e.get("ours")));
        Files.writeString(d.resolve("mods").resolve(NAME), "broken");
        log.clear();
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.contains(out(), "1 file(s) missing or changed: " + NAME);
        T.check(Arrays.equals(w.friendsJar, Files.readAllBytes(d.resolve("mods").resolve(NAME))), "repaired");
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.check(!Files.exists(d.resolve("mods").resolve(NAME)), "gone from mods/");
        T.check(Files.isRegularFile(d.resolve(Core.REMOVED).resolve(NAME)), "moved out");
    }

    public void testAJarThatDoesNotMatchItsSha512WritesNothing() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        w.blobs.put(URL, World.jar("moddyfriends", "# tampered"));
        T.raises(Refuse.class, NAME + ": its sha512 does not match",
                () -> cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"));
        T.eq(List.of(), Case.names(d.resolve("mods")));
    }

    public void testARerunMovesTheHostToTheBundlesVersion() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        T.eq(0, cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"));
        byte[] data = World.jar("moddyfriends", "# 0.1.1");
        String tag = "moddyfriends-0.1.1-mc1.21.8", name = "moddyfriends-0.1.1+mc1.21.8.jar";
        String url = "https://github.com/" + Bundle.FRIENDS_REPO + "/releases/download/" + tag + "/moddyfriends-0.1.1%2Bmc1.21.8.jar";
        w.blobs.put(url, data);
        Json.map(Bundle.version(w.bundle, "1.21.8").get("mods")).put("moddyfriends", Json.obj("tag", tag, "version_number", "0.1.1",
                "filename", name, "url", url, "size", (long) data.length, "prerelease", false, "sha512", Files2.hash(data, "sha512")));
        w.bundle.remove("interim");
        Bundle.validate(w.bundle);
        w.writeBundle();
        log.clear();
        T.eq(0, cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"));
        T.check(!out().contains("pre-release"), "no pre-release note");
        T.check(Files.isRegularFile(d.resolve("mods").resolve(name)), "0.1.1 installed");
        T.check(!Files.exists(d.resolve("mods").resolve(NAME)), "0.1.0 gone");
        T.check(Files.isRegularFile(d.resolve(Core.REPLACED).resolve(NAME)), "place() moved the older jar of the same mod id");
        T.eq(url, entry(d).get("url"));
        T.eq(List.of(), State.read(d).get("replaced"));
    }

    public void testJoinInstallsItAndARerunRepairsIt() throws Exception {
        String code = w.code();
        T.eq(0, cli("join", code, "--yes", "--minecraft-dir", mc.toString()));
        Path g = mc.resolve("instances/moddy-friends-exampleplayer-1.21.8");
        T.check(Arrays.equals(w.friendsJar, Files.readAllBytes(g.resolve("mods").resolve(NAME))), "the pinned jar");
        T.contains(out(), "NOTE: Moddy Friends 0.1.0 is a pre-release");
        T.eq(URL, entry(g).get("url"));
        Files.delete(g.resolve("mods").resolve(NAME));
        T.eq(0, cli("join", code, "--yes", "--minecraft-dir", mc.toString()));
        T.check(Files.isRegularFile(g.resolve("mods").resolve(NAME)), "repaired by the re-run");
    }

    public void testHostingAnUnsupportedVersionSaysWhy() throws Exception {
        Path d = World.curseforge(cf, "Old", "1.21.1", "21.1.268");
        T.raises(Refuse.class, "Moddy Friends is not released for this version yet",
                () -> cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"));
    }
}
