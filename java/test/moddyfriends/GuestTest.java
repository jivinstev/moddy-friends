package moddyfriends;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** join, repair and uninstall: a guest profile in a fake .minecraft, the NeoForge step faked (tests/test_guest.py). */
public class GuestTest extends Case {
    Path lp;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        lp = mc.resolve("launcher_profiles.json");
        Files.writeString(lp, Json.prettyInOrder(Json.obj("profiles", Json.obj("mine", Json.obj("name", "Mine",
                "lastVersionId", "1.21.8", "type", "custom")), "settings", Json.obj("x", 1L), "version", 3L)));
    }

    int join(String code, String... extra) throws Exception {
        List<String> a = new ArrayList<>(List.of("join", code, "--yes", "--minecraft-dir", mc.toString()));
        a.addAll(List.of(extra));
        return cli(roots, null, a.toArray(new String[0]));
    }

    Path dir(String v) {
        return mc.resolve("instances").resolve("moddy-friends-exampleplayer-" + v);
    }

    Path dir() {
        return dir("1.21.8");
    }

    public void testJoinMakesANewProfileWithTheHostsSet() throws Exception {
        T.eq(0, join(w.code("worlds", List.of("isle"))));
        Path d = dir();
        T.eq(List.of("automodpack-1.21.8.jar", "e4all-1.21.8.jar", "moddingfromamod-1.0.9+mc1.21.8.jar", "moddyisle-0.1.7+mc1.21.8.jar",
                "voicechat-1.21.8.jar"), Case.names(d.resolve("mods")));
        T.eq(1, gameCalls.size());
        T.eq(List.of(mc.toString(), "1.21.8", "21.8.57", false), Arrays.asList(gameCalls.get(0)));
        Map<String, Object> l = Json.map(Json.parse(Files.readString(lp)));
        Map<String, Object> p = Json.map(Json.map(l.get("profiles")).get("moddy-friends-exampleplayer-1.21.8"));
        T.eq(List.of("Play with ExamplePlayer", "neoforge-21.8.57", d.toString()), List.of(p.get("name"), p.get("lastVersionId"), p.get("gameDir")));
        T.eq(Json.obj("name", "Mine", "lastVersionId", "1.21.8", "type", "custom"), Json.map(l.get("profiles")).get("mine"));
        T.eq(Json.obj("x", 1L), l.get("settings"));
        T.eq(List.of("profiles", "settings", "version"), new ArrayList<>(l.keySet()));
        boolean bak = false;
        for (Path x : Files2.children(mc)) bak |= x.getFileName().toString().matches("launcher_profiles\\.json\\.mmvu-.*\\.bak");
        T.check(bak, "a backup of launcher_profiles.json");
        Map<String, Object> st = State.read(d);
        T.eq(List.of("guest", World.UUID, "1.0.9", List.of("isle")), List.of(st.get("role"), Json.map(st.get("host")).get("uuid"),
                st.get("moddy"), st.get("worlds")));
        // AutoModpack's first install of the host's pack keeps Moddy Friends in mods/ (it reads this before any mod)
        T.eq(Configs.AMP_CLIENT_NEW, Files.readString(d.resolve(Configs.AMP_CLIENT)));
        T.eq(List.of(Json.obj("path", Configs.AMP_CLIENT, "kind", "pin", "created", true, "sha256",
                Files2.hash(Configs.AMP_CLIENT_NEW.getBytes(java.nio.charset.StandardCharsets.UTF_8), "sha256"))), st.get("config"));
        T.contains(out(), "pick the profile \"Play with ExamplePlayer\"");
        T.contains(out(), "Ask ExamplePlayer to add your Java name to their friends list");
        T.contains(out(), "Direct Connection");
        T.contains(out(), "ExamplePlayer's other mods and settings come from ExamplePlayer's game when you first join "
                + "(AutoModpack); they stay in this profile, never in your own games.");
        T.contains(out(), "a guardian must allow multiplayer");
    }

    public void testRerunWithTheSameCodeIsARepairAndChangesNothing() throws Exception {
        String code = w.code();
        join(code);
        Path d = dir();
        byte[] lpBefore = Files.readAllBytes(lp);
        int n = w.calls.size();
        log.clear();
        T.eq(0, join(code));
        T.check(Arrays.equals(lpBefore, Files.readAllBytes(lp)), "launcher_profiles.json untouched");
        T.eq(n, w.calls.size());
        Files.writeString(d.resolve(Configs.AMP_CLIENT), "selected-modpack: \"x\"\npinned-mod-ids: []\n");   // AutoModpack rewrote it
        join(code);
        T.eq("selected-modpack: \"x\"\npinned-mod-ids: [moddyfriends, moddingfromamod, moddyisle, moddyarena]\n",
                Files.readString(d.resolve(Configs.AMP_CLIENT)));
        Files.delete(d.resolve("mods/voicechat-1.21.8.jar"));
        join(code);
        T.check(Files.isRegularFile(d.resolve("mods/voicechat-1.21.8.jar")), "put back");
    }

    public void testNoModdyForTheVersionWarns() throws Exception {
        T.eq(0, join(w.code("mc", "1.21.1", "neo", "21.1.268", "moddy", null)));
        T.contains(out(), "Moddy is not available for Minecraft 1.21.1");
        for (String x : Case.names(dir("1.21.1").resolve("mods"))) T.check(!x.startsWith("moddingfromamod"), x);
    }

    public void testBadInvitationsDownloadNothing() throws Exception {
        String good = w.code();
        Object[][] cases = {{good.substring(0, good.length() - 3), "invitation refused"}, {w.code("neo", "21.8.50"), "pins NeoForge 21.8.57"},
                {w.code("mc", "1.21.4", "neo", "21.4.161"), "is not supported: not in this bundle"},
                {w.code("moddy", "1.0.12"), "Moddy 1.0.12"}, {w.code("bundle", "2026-12-09.1"), "not published"}};
        for (Object[] c : cases) T.raises(Refuse.class, (String) c[1], () -> join((String) c[0]));
        // only the lookup of the bundle the invitation names (F27: on the rolling bundles release)
        T.check(w.calls.stream().noneMatch(c -> c.startsWith("https://") && !c.startsWith(Bundle.DOWNLOADS + "bundle-")),
                "nothing downloaded");
        T.eq(0, gameCalls.size());
        T.check(!Files.exists(mc.resolve("instances")), "nothing made");
    }

    public void testAFolderWeDidNotMakeIsRefused() throws Exception {
        Files.createDirectories(dir().resolve("saves"));
        T.raises(Refuse.class, "not made by this installer", () -> join(w.code()));
    }

    public void testDryRun() throws Exception {
        T.eq(0, join(w.code(), "--dry-run"));
        T.eq(List.of(mc.toString(), "1.21.8", "21.8.57", true), Arrays.asList(gameCalls.get(0)));
        T.check(!Files.exists(mc.resolve("instances")), "nothing made");
    }

    public void testRepairRestoresOnlyOwnedFiles() throws Exception {
        join(w.code());
        Path d = dir();
        Path theirs = d.resolve("mods/their-mod.jar");
        Files.write(theirs, World.jar("theirs", ""));
        Files.writeString(d.resolve("mods/moddingfromamod-1.0.9+mc1.21.8.jar"), "broken");
        Files.delete(d.resolve("mods/e4all-1.21.8.jar"));
        log.clear();
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        for (Object fo : Json.list(State.read(d).get("files"))) {
            Map<String, Object> f = Json.map(fo);
            T.eq(f.get("sha256"), Files2.hashFile(d.resolve((String) f.get("path")), "sha256"));
        }
        T.check(Arrays.equals(World.jar("theirs", ""), Files.readAllBytes(theirs)), "theirs untouched");
        T.contains(out(), "2 file(s) missing or changed");
        int n = w.calls.size();
        log.clear();
        cli("repair", "--instance", d.toString(), "--yes");
        T.contains(out(), "nothing to do");
        T.eq(n, w.calls.size());
    }

    public void testRepairFindsTheInstallByItself() throws Exception {
        join(w.code());
        Files.delete(dir().resolve("mods/e4all-1.21.8.jar"));
        T.eq(0, cli(List.of(), null, "repair", "--minecraft-dir", mc.toString(), "--yes"));
        T.check(Files.isRegularFile(dir().resolve("mods/e4all-1.21.8.jar")), "put back");
    }

    public void testUninstallLeavesWorldsAndOthersFiles() throws Exception {
        join(w.code());
        Path d = dir();
        Files.createDirectories(d.resolve("saves/Our World"));
        Files.writeString(d.resolve("saves/Our World/level.dat"), "world");
        Files.write(d.resolve("mods/their-mod.jar"), World.jar("theirs", ""));
        Files.writeString(d.resolve("options.txt"), "fov:90\n");
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.eq(List.of("their-mod.jar"), Case.names(d.resolve("mods")));
        T.eq(List.of("automodpack-1.21.8.jar", "e4all-1.21.8.jar", "moddingfromamod-1.0.9+mc1.21.8.jar", "voicechat-1.21.8.jar"),
                Case.names(d.resolve(Core.REMOVED)));
        T.eq("world", Files.readString(d.resolve("saves/Our World/level.dat")));
        T.check(Files.isRegularFile(d.resolve("options.txt")), "options kept");
        T.check(!Files.exists(State.path(d)), "state file gone");
        T.contains(out(), "The launcher profile stays");
        T.raises(Refuse.class, "installed nothing there", () -> cli("uninstall", "--instance", d.toString(), "--yes"));
    }

    public void testUninstallLeavesAJarThatWasThereBefore() throws Exception {
        Path d = World.curseforge(tmp.resolve("cf"), "Pack", "1.21.8", "21.8.57");
        Map<String, Object> pre = HostTest.at(w.bundle, "versions", "1.21.8", "moddy", "prerelease");
        Files.write(d.resolve("mods").resolve((String) pre.get("asset")), w.blobs.get(pre.get("url")));
        cli(List.of(), null, "host", "--instance", d.toString(), "--name", "exampleplayer", "--yes");
        cli(List.of(), null, "uninstall", "--instance", d.toString(), "--yes");
        T.eq(List.of(pre.get("asset")), Case.names(d.resolve("mods")));
    }

    public void testATamperedStateFileIsRefused() throws Exception {
        join(w.code());
        Path d = dir();
        Map<String, Object> st = Json.map(Json.parse(Files.readString(State.path(d))));
        Json.map(Json.list(st.get("files")).get(0)).put("url", "https://example.invalid/evil.jar");
        Files.writeString(State.path(d), Json.compact(st));
        T.raises(Refuse.class, "not one this installer writes", () -> cli("repair", "--instance", d.toString(), "--yes"));
        T.raises(Refuse.BadState.class, null, () -> join(w.code()));
        Files.writeString(State.path(d), "{\"tool\": \"moddy-friends\", \"schema\": 2}");
        T.raises(Refuse.BadState.class, "schema 2", () -> State.read(d));
        Files.writeString(State.path(d), "nope");
        T.raises(Refuse.BadState.class, "not readable JSON", () -> State.read(d));
    }

    public void testADownloadThatDoesNotMatchWritesNothing() throws Exception {
        String url = (String) HostTest.at(w.bundle, "versions", "1.21.8", "moddy", "release").get("url");
        w.blobs.put(url, World.jar("moddingfromamod", "# tampered"));
        T.raises(Refuse.class, "does not match", () -> join(w.code()));
        T.eq(List.of(), Case.names(dir().resolve("mods")));
        T.eq(null, State.read(dir()));
    }

    public void testAJoinForAnUnsupportedVersionGivesTheReason() throws Exception {
        T.raises(Refuse.class, "invitation refused: Minecraft 1.21.9 is not supported: no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9",
                () -> join(w.code("mc", "1.21.9", "neo", "21.9.16", "moddy", null)));
        T.eq(0, gameCalls.size());
        T.check(!Files.exists(dir("1.21.9")), "nothing made");
    }

    public void testInviteDecodePrintsIt() throws Exception {
        T.eq(0, cli("invite", "--decode", w.code()));
        T.eq("ExamplePlayer", Json.map(Json.map(Json.parse(out())).get("host")).get("name"));
    }

    /** The launcher's profiles file keeps every other key and profile, in order, byte for byte where untouched. */
    public void testLauncherProfilesKeepEverythingElse() throws Exception {
        String original = "{\n  \"profiles\" : {\n    \"a\" : {\"name\": \"A\", \"icon\": \"Grass\", \"lastVersionId\": \"latest-release\", "
                + "\"javaArgs\": \"-Xmx4G\", \"extra\": {\"deep\": [1, 2.5, null, \"\\u00e9\"]}},\n    \"z\": {\"name\": \"Z\"}\n  },\n"
                + "  \"settings\" : {\"enableSnapshots\": true, \"locale\": \"fr-fr\"},\n  \"version\" : 3,\n  \"clientToken\": \"not-ours\"\n}";
        Files.writeString(lp, original, StandardCharsets.UTF_8);
        join(w.code());
        Map<String, Object> before = Json.map(Json.parse(original)), after = Json.map(Json.parse(Files.readString(lp)));
        T.eq(List.of("profiles", "settings", "version", "clientToken"), new ArrayList<>(after.keySet()));
        T.eq(before.get("settings"), after.get("settings"));
        T.eq("not-ours", after.get("clientToken"));
        Map<String, Object> pb = Json.map(before.get("profiles")), pa = Json.map(after.get("profiles"));
        T.eq(List.of("a", "z", "moddy-friends-exampleplayer-1.21.8"), new ArrayList<>(pa.keySet()));
        T.eq(pb.get("a"), pa.get("a"));
        T.eq(pb.get("z"), pa.get("z"));
        String bak = null;
        for (Path x : Files2.children(mc)) if (x.getFileName().toString().endsWith(".bak")) bak = Files.readString(x);
        T.eq(original, bak);
    }

    public void testNoLauncherProfilesFileIsRefusedClearly() throws Exception {
        Files.delete(lp);
        T.raises(Refuse.class, "open the Minecraft Launcher once", () -> join(w.code()));
    }

    // ── join <code> from the command line or the paste line (#22): the code is untrusted text ─────────────────────

    static String b64(String json) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    /** Codes a page, a message or a person could put on the paste line: every one is refused before anything is written. */
    static List<String> hostileCodes() {
        String u = World.UUID;
        List<String> c = new ArrayList<>(List.of(
                "",
                " ",
                "../../../../etc/passwd",
                "C:\\Windows\\System32",
                "$(touch /tmp/x)",
                "`id`",
                "a;rm -rf ~",
                "https://evil.example/x?i=%00",
                "x".repeat(200000),
                "abc\u0000def",
                "\u202e\u202dcode",
                b64("{\"v\":1}"),
                b64("[1,2,3]"),
                b64("{\"v\":9,\"host\":{}}"),
                b64("{\"v\":1,\"host\":{\"name\":\"../../evil\",\"uuid\":\"" + u + "\"},\"mc\":\"1.21.8\",\"neo\":\"21.8.57\","
                        + "\"bundle\":\"2026-12-02.1\",\"moddy\":null,\"worlds\":[]}"),
                b64("{\"v\":1,\"host\":{\"name\":\"ExamplePlayer\",\"uuid\":\"" + u + "\"},\"mc\":\"1.21.8/../../x\","
                        + "\"neo\":\"21.8.57\",\"bundle\":\"2026-12-02.1\",\"moddy\":null,\"worlds\":[]}"),
                b64("{\"v\":1,\"host\":{\"name\":\"ExamplePlayer\",\"uuid\":\"" + u + "\"},\"mc\":\"1.21.8\","
                        + "\"neo\":\"21.8.57 && calc\",\"bundle\":\"2026-12-02.1\",\"moddy\":null,\"worlds\":[]}"),
                b64("{\"v\":1,\"host\":{\"name\":\"ExamplePlayer\",\"uuid\":\"" + u + "\"},\"mc\":\"1.21.8\","
                        + "\"neo\":\"21.8.57\",\"bundle\":\"../../../tmp/b\",\"moddy\":null,\"worlds\":[]}"),
                b64("{\"v\":1,\"host\":{\"name\":\"ExamplePlayer\",\"uuid\":\"" + u + "\"},\"mc\":\"1.21.8\","
                        + "\"neo\":\"21.8.57\",\"bundle\":\"2026-12-02.1\",\"moddy\":\"1.0.9\",\"worlds\":[\"../x\"]}"),
                b64("{\"v\":1,\"v\":1}")));
        return c;
    }

    public void testAHostileCodeFromTheCommandLineIsRefusedBeforeAnythingIsWritten() throws Exception {
        byte[] lpBefore = Files.readAllBytes(lp);
        for (String code : hostileCodes()) {
            log.clear();
            try {
                T.raises(Refuse.class, "invitation refused", () -> cli(roots, null, "join", code, "--yes", "--minecraft-dir",
                        mc.toString()));
            } catch (AssertionError e) {
                throw new AssertionError(e.getMessage() + " for the code " + (code.length() > 80 ? code.substring(0, 80) : code), e);
            }
            T.check(!Files.exists(mc.resolve("instances")), "nothing written for " + code.substring(0, Math.min(40, code.length())));
            T.check(java.util.Arrays.equals(lpBefore, Files.readAllBytes(lp)), "launcher profiles untouched");
            T.eq(0, gameCalls.size());
            synchronized (w.calls) {
                for (String c : w.calls) T.check(!c.contains("evil.example") && !c.contains("/tmp/b"), "no hostile fetch: " + c);
            }
        }
        // a field an invitation does not have is never read: a URL in one fetches nothing
        log.clear();
        T.eq(0, cli(roots, null, "join", b64("{\"v\":1,\"host\":{\"name\":\"ExamplePlayer\",\"uuid\":\"" + World.UUID
                + "\"},\"mc\":\"1.21.8\",\"neo\":\"21.8.57\",\"bundle\":\"2026-12-02.1\",\"moddy\":null,\"worlds\":[],"
                + "\"url\":\"https://evil.example/x.jar\"}"), "--yes", "--dry-run", "--minecraft-dir", mc.toString()));
        synchronized (w.calls) {
            for (String c : w.calls) T.check(!c.contains("evil.example"), "no fetch from a field the invitation does not have: " + c);
        }
        T.check(!Files.exists(mc.resolve("instances")), "a dry run writes nothing");
        // and the same codes open the window at what is wrong with them, never a confirmation (Main.windowFor routes
        // join <code> to the window, which runs the same checks)
        for (String code : hostileCodes())
            T.raises(Refuse.class, "invitation refused", () -> Core.planJoin(code, mc, w, new Core.Context()));
    }

    public void testJoinWithACodeAloneOpensTheWindowAndWithYesOrNoDisplayRunsTheCommand() {
        String code = w.code();
        T.eq(code, Main.windowFor(new String[]{"join", code}, false));
        T.eq(null, Main.windowFor(new String[]{"join", code}, true));
        T.eq(null, Main.windowFor(new String[]{"join", code, "--yes"}, false));
        T.eq(null, Main.windowFor(new String[]{"join", code, "--dry-run"}, false));
        T.eq(null, Main.windowFor(new String[]{"join", "--yes"}, false));
        T.eq("", Main.windowFor(new String[]{}, false));
        T.eq(code, Main.windowFor(new String[]{code}, false));
        T.eq(code, Main.windowFor(new String[]{"gui", code}, false));
        T.eq(null, Main.windowFor(new String[]{"solo"}, false));
        T.eq(null, Main.windowFor(new String[]{"host"}, false));
    }
}
