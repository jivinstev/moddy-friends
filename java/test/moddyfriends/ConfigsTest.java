package moddyfriends;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The settings the host's install writes (Configs; tests/test_configs.py): e4all's two keys, AutoModpack's server.conf,
 * and what repair and uninstall do with them. The expected bytes come from tests/fixtures/configs/, which the Python
 * tests read too.
 */
public class ConfigsTest extends Case {
    static final Path FIX = T.root().resolve("tests/fixtures/configs");

    static String fixture(String name) throws Exception {
        return new String(Files.readAllBytes(FIX.resolve(name)), StandardCharsets.UTF_8);
    }

    public void testTheSharedFixtures() throws Exception {
        List<Object> cases = Json.list(Json.parse(fixture("set-keys.json")));
        T.check(!cases.isEmpty(), "the shared cases are there");
        for (Object o : cases) {
            Map<String, Object> c = Json.map(o);
            T.eq(c.get("out"), Configs.setKeys((String) c.get("in"), Configs.E4ALL_KEYS), (String) c.get("why"));
        }
    }

    public void testOnlyOurKeysChangeAndOnlyAboveTheFirstTable() {
        String text = "# e4all\nofflineMode = true\nwelcomeShown=false\nport = 25565\n[advanced]\nofflineMode = true\n";
        T.eq("# e4all\nofflineMode = false\nwelcomeShown = true\nport = 25565\n[advanced]\nofflineMode = true\n",
                Configs.setKeys(text, Configs.E4ALL_KEYS));
    }

    public void testAFileThatAlreadySaysItIsLeftByteForByte() {
        String text = "welcomeShown = true   # seen\r\nofflineMode   =   false\r\n";
        T.eq(text, Configs.setKeys(text, Configs.E4ALL_KEYS));
        T.check(Configs.keysOk(text, Configs.E4ALL_KEYS), "keys ok");
    }

    public void testMissingKeysGoAtTheTopInTheFilesLineEnding() {
        T.eq("offlineMode = false\r\nwelcomeShown = true\r\nport = 1\r\n", Configs.setKeys("port = 1\r\n", Configs.E4ALL_KEYS));
    }

    public void testTheNewFilesAreTheSharedFixtures() throws Exception {
        T.eq(fixture("e4all.toml"), Configs.E4ALL_NEW);
        T.eq(fixture("server.conf"), Configs.AMP_NEW);
        T.eq(fixture("client.conf"), Configs.AMP_CLIENT_NEW);
    }

    /** F29: Moddy and every World a bundle can install stay out of the pack and are pinned, named off Invite.WORLDS. */
    public void testModdyAndItsWorldsStayOutAndArePinned() {
        T.eq(List.of("moddingfromamod", "moddyisle", "moddyarena"), Configs.sharedIds());
        T.eq(List.of("mods/moddyfriends*.jar", "mods/moddingfromamod-*.jar", "mods/moddyisle-*.jar", "mods/moddyarena-*.jar"),
                Configs.excludeGlobs());
        T.eq(List.of("moddyfriends", "moddingfromamod", "moddyisle", "moddyarena"), Configs.pinIds());
        T.eq("pinned-mod-ids: [moddyfriends, moddingfromamod, moddyisle, moddyarena]\n", Configs.AMP_CLIENT_NEW);
        T.eq(Configs.AMP_NEW, Configs.ampExclude(Configs.AMP_NEW, Configs.excludeGlobs()));
        for (String g : Configs.excludeGlobs()) T.contains(Configs.AMP_NEW, "\"" + g + "\"");
    }

    public void testTheSharedExcludeFixtures() throws Exception {
        List<Object> cases = Json.list(Json.parse(fixture("amp-exclude.json")));
        T.check(!cases.isEmpty(), "the shared cases are there");
        for (Object o : cases) {
            Map<String, Object> c = Json.map(o);
            T.eq(c.get("out"), Configs.ampExclude((String) c.get("in"), List.of(Configs.OWN_JAR)), (String) c.get("why"));
        }
        String same = (String) Json.map(cases.get(2)).get("in");
        T.check(Configs.ampExclude(same, List.of(Configs.OWN_JAR)) == same, "unchanged: the same string, so no write");
    }

    public void testTheNewServerConfLeavesModdyFriendsOut() {
        T.eq(Configs.AMP_NEW, Configs.ampExclude(Configs.AMP_NEW, List.of(Configs.OWN_JAR)));
    }

    public void testAmpPinAll() {
        T.eq(Configs.AMP_CLIENT_NEW, Configs.ampPinAll("", Configs.pinIds()));
        String mine = "pinned-mod-ids: [jei, moddyfriends]\r\n";
        T.eq("pinned-mod-ids: [jei, moddyfriends, moddingfromamod, moddyisle, moddyarena]\r\n", Configs.ampPinAll(mine, Configs.pinIds()));
        T.check(Configs.ampPinAll(Configs.AMP_CLIENT_NEW, Configs.pinIds()) == Configs.AMP_CLIENT_NEW, "unchanged: the same string");
        T.eq(null, Configs.ampPinAll("pinned-mod-ids: [\n  jei\n]\n", Configs.pinIds()));
    }

    public void testTheSharedPinFixtures() throws Exception {
        List<Object> cases = Json.list(Json.parse(fixture("amp-pin.json")));
        T.check(!cases.isEmpty(), "the shared cases are there");
        for (Object o : cases) {
            Map<String, Object> c = Json.map(o);
            T.eq(c.get("out"), Configs.ampPin((String) c.get("in"), Configs.OWN_ID), (String) c.get("why"));
        }
        String same = (String) Json.map(cases.get(3)).get("in");
        T.check(Configs.ampPin(same, Configs.OWN_ID) == same, "unchanged: the same string, so no write");
        T.eq("pinned-mod-ids: [moddyfriends]\n", Configs.ampPin("", Configs.OWN_ID));
    }

    public void testEntries() {
        Map<String, Object> good = Json.obj("path", Configs.E4ALL, "kind", "keys", "created", true, "sha256", "0".repeat(64));
        T.check(Configs.checkEntry(good), "good");
        Object[][] bad = {{"path", "../x"}, {"kind", "file"}, {"created", "yes"}, {"sha256", "x"}};
        for (Object[] b : bad) {
            Map<String, Object> e = new LinkedHashMap<>(good);
            e.put((String) b[0], b[1]);
            T.check(!Configs.checkEntry(e), "refused: " + e);
        }
        T.check(!Configs.checkEntry("config"), "refused: a string");
    }

    // ── through host, repair and uninstall ────────────────────────────────────────────────────────────────────────

    Path d;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
    }

    int host() throws Exception {
        return cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes", "--minecraft-dir", mc.toString());
    }

    List<Object> config() {
        return Json.list(State.read(d).get("config"));
    }

    public void testAFreshInstanceGetsBothFiles() throws Exception {
        T.eq(0, host());
        T.eq(Configs.E4ALL_NEW, Files.readString(d.resolve(Configs.E4ALL)));
        T.eq(Configs.AMP_NEW, Files.readString(d.resolve(Configs.AMP)));
        List<Object> got = new ArrayList<>();
        for (Object c : config()) got.add(List.of(Json.map(c).get("path"), Json.map(c).get("kind"), Json.map(c).get("created")));
        T.eq(Configs.AMP_CLIENT_NEW, Files.readString(d.resolve(Configs.AMP_CLIENT)));
        T.eq(List.of(List.of(Configs.E4ALL, "keys", true), List.of(Configs.AMP, "file", true),
                List.of(Configs.AMP_CLIENT, "pin", true)), got);
        T.contains(out(), "config/e4all/e4all.toml: Online Mode on");
        T.check(!State.read(d).containsKey("mods"), "F12's list is retired");
    }

    public void testAnExistingE4allFileKeepsEveryOtherLine() throws Exception {
        Path p = d.resolve(Configs.E4ALL);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "offlineMode = true\nport = 25565\nwelcomeShown = false\n[extra]\nx = 1\n");
        host();
        T.eq("offlineMode = false\nport = 25565\nwelcomeShown = true\n[extra]\nx = 1\n", Files.readString(p));
        T.eq(Json.obj("path", Configs.E4ALL, "kind", "keys", "created", false, "sha256", null), config().get(0));
        log.clear();
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.check(Files.isRegularFile(p), "not ours to delete");
    }

    public void testAnExistingServerConfIsTheHosts() throws Exception {
        Path p = d.resolve(Configs.AMP);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "modpack { name: \"mine\" }\n");
        host();
        T.eq("modpack { name: \"mine\" }\n", Files.readString(p));
        T.contains(out(), "NOTE: automodpack/server.conf has no one-line exclude list: AutoModpack's settings are left as you have them");
        log.clear();
        host();                                                   // a second run keeps saying it
        T.contains(out(), "NOTE: automodpack/server.conf has no one-line exclude list");
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.check(Files.isRegularFile(p), "the host's file stays");
    }

    public void testAnExistingServerConfGetsOnlyTheExclusion() throws Exception {
        Path p = d.resolve(Configs.AMP);
        Files.createDirectories(p.getParent());
        String mine = "bind-port: 9\r\nmodpack: {\r\n  General: {\r\n    main: {\r\n      exclude: [kubejs/server_scripts/**]\r\n    }\r\n  }\r\n}\r\n";
        Files.writeString(p, mine);
        host();
        String want = mine.replace("kubejs/server_scripts/**]", "kubejs/server_scripts/**, \"mods/moddyfriends*.jar\", "
                + "\"mods/moddingfromamod-*.jar\", \"mods/moddyisle-*.jar\", \"mods/moddyarena-*.jar\"]");
        T.eq(want, Files.readString(p));
        T.contains(out(), "  automodpack/server.conf: Moddy Friends, Moddy and Moddy Worlds left out of your friends' pack");
        T.eq(Json.obj("path", Configs.AMP, "kind", "file", "created", false, "sha256", null), config().get(1));
        log.clear();
        host();                                                   // already there: no write
        T.eq(want, Files.readString(p));
        T.check(!out().contains("left out of your friends' pack"), "no second write");
        Files.writeString(p, mine);                               // AutoModpack, or the host, dropped it
        log.clear();
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.eq(want, Files.readString(p));
        T.contains(out(), "  put back automodpack/server.conf");
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.check(Files.isRegularFile(p), "the host's file: never deleted");
    }

    public void testASecondRunChangesNothingAndKeepsCreated() throws Exception {
        host();
        List<Object> first = config();
        Map<String, Object> before = new LinkedHashMap<>();
        for (String c : Configs.PATHS) before.put(c, Files.getLastModifiedTime(d.resolve(c)));
        log.clear();
        host();
        T.eq(first, config());
        Map<String, Object> after = new LinkedHashMap<>();
        for (String c : Configs.PATHS) after.put(c, Files.getLastModifiedTime(d.resolve(c)));
        T.eq(before, after);
        T.check(!out().contains("NOTE: automodpack"), "no note for our own file");
    }

    public void testRepairPutsBackOurKeysAndOurFilesOnly() throws Exception {
        host();
        Path e4 = d.resolve(Configs.E4ALL);
        Files.writeString(e4, "offlineMode = true\nwelcomeShown = true\nport = 1\n");     // someone turned Online Mode off
        Files.delete(d.resolve(Configs.AMP));
        log.clear();
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.eq("offlineMode = false\nwelcomeShown = true\nport = 1\n", Files.readString(e4));
        T.eq(Configs.AMP_NEW, Files.readString(d.resolve(Configs.AMP)));
        T.contains(out(), "  put back config/e4all/e4all.toml");
        T.contains(out(), "  put back automodpack/server.conf");
    }

    public void testAnExistingClientConfGetsOnlyThePinAndRepairKeepsIt() throws Exception {
        Path p = d.resolve(Configs.AMP_CLIENT);
        Files.createDirectories(p.getParent());
        String mine = "selected-modpack: \"x\"\r\npinned-mod-ids: [jei]\r\n";
        Files.writeString(p, mine);
        host();
        String want = "selected-modpack: \"x\"\r\npinned-mod-ids: [jei, moddyfriends, moddingfromamod, moddyisle, moddyarena]\r\n";
        T.eq(want, Files.readString(p));
        T.contains(out(), "  automodpack/client.conf: AutoModpack keeps Moddy Friends, Moddy and Moddy Worlds in your mods folder");
        T.eq(Json.obj("path", Configs.AMP_CLIENT, "kind", "pin", "created", false, "sha256", null), config().get(2));
        Files.writeString(p, mine);                               // the player dropped it
        log.clear();
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.eq(want, Files.readString(p));
        T.contains(out(), "  put back automodpack/client.conf");
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.check(Files.isRegularFile(p), "the player's file: never deleted");
    }

    public void testAClientConfListOverSeveralLinesIsLeftAlone() throws Exception {
        Path p = d.resolve(Configs.AMP_CLIENT);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "pinned-mod-ids: [\n  jei\n]\n");
        host();
        T.eq("pinned-mod-ids: [\n  jei\n]\n", Files.readString(p));
        T.contains(out(), "NOTE: automodpack/client.conf has no one-line pinned-mod-ids list");
    }

    public void testUninstallDeletesOnlyUnchangedFilesItMade() throws Exception {
        host();
        Files.writeString(d.resolve(Configs.E4ALL), "offlineMode = false\nwelcomeShown = true\nport = 7\n");   // e4all rewrote it
        log.clear();
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.check(Files.isRegularFile(d.resolve(Configs.E4ALL)), "changed: kept");
        T.check(!Files.exists(d.resolve(Configs.AMP)), "unchanged: removed");
        T.contains(out(), "  removed automodpack/server.conf (nothing had changed it)");
    }

    /** The files an install from before F29 wrote: Moddy Friends alone excluded and pinned. */
    static final String OLD_AMP = Configs.AMP_NEW.replace(", \"mods/moddingfromamod-*.jar\", \"mods/moddyisle-*.jar\", \"mods/moddyarena-*.jar\"", "");
    static final String OLD_CLIENT = "pinned-mod-ids: [moddyfriends]\n";

    /** Puts the two AutoModpack files back as an install from before F29 left them, recorded as made by it. */
    void olderInstall() throws Exception {
        T.check(!OLD_AMP.equals(Configs.AMP_NEW), "the old file differs");
        Files.writeString(d.resolve(Configs.AMP), OLD_AMP);
        Files.writeString(d.resolve(Configs.AMP_CLIENT), OLD_CLIENT);
        Map<String, Object> st = Json.map(Json.parse(Files.readString(State.path(d))));
        List<Object> cfg = new ArrayList<>();
        for (Object o : Json.list(st.get("config"))) {
            Map<String, Object> c = new LinkedHashMap<>(Json.map(o));
            if (Configs.AMP.equals(c.get("path"))) c.put("sha256", Configs.sha256(OLD_AMP));
            if (Configs.AMP_CLIENT.equals(c.get("path"))) c.put("sha256", Configs.sha256(OLD_CLIENT));
            cfg.add(c);
        }
        st.put("config", cfg);
        Files.writeString(State.path(d), Json.compact(st));
    }

    public void testRepairBringsAnOlderInstallsFilesUpToDateAndKeepsThemOurs() throws Exception {
        host();
        olderInstall();
        log.clear();
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.eq(Configs.AMP_NEW, Files.readString(d.resolve(Configs.AMP)));
        T.eq(Configs.AMP_CLIENT_NEW, Files.readString(d.resolve(Configs.AMP_CLIENT)));
        T.contains(out(), "  put back automodpack/server.conf");
        T.contains(out(), "  put back automodpack/client.conf");
        log.clear();
        cli("uninstall", "--instance", d.toString(), "--yes");          // still ours: its new bytes were recorded
        T.check(!Files.exists(d.resolve(Configs.AMP)), "server.conf: ours, removed");
        T.check(!Files.exists(d.resolve(Configs.AMP_CLIENT)), "client.conf: ours, removed");
    }

    public void testHostingAgainBringsAnOlderInstallsFilesUpToDate() throws Exception {
        host();
        olderInstall();
        log.clear();
        host();
        T.eq(Configs.AMP_NEW, Files.readString(d.resolve(Configs.AMP)));
        T.eq(Configs.AMP_CLIENT_NEW, Files.readString(d.resolve(Configs.AMP_CLIENT)));
        for (Object o : config()) {
            Map<String, Object> c = Json.map(o);
            if (!Configs.E4ALL.equals(c.get("path")))
                T.eq(Configs.sha256(Files.readString(d.resolve((String) c.get("path")))), c.get("sha256"), (String) c.get("path"));
        }
    }

    public void testAnOlderFileTheHostEditedIsNoLongerRecordedAsOurs() throws Exception {
        host();
        olderInstall();
        Files.writeString(d.resolve(Configs.AMP_CLIENT), "pinned-mod-ids: [moddyfriends, jei]\n");    // the player's edit
        log.clear();
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.eq("pinned-mod-ids: [moddyfriends, jei, moddingfromamod, moddyisle, moddyarena]\n", Files.readString(d.resolve(Configs.AMP_CLIENT)));
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.check(Files.isRegularFile(d.resolve(Configs.AMP_CLIENT)), "changed by the player: kept");
    }

    public void testNoModdyWithAModdyJarOfTheHostsOwnSaysFriendsCannotJoin() throws Exception {
        Files.createDirectories(d.resolve("mods"));
        Files.writeString(d.resolve("mods/moddingfromamod-1.0.0+mc1.21.8.jar"), "x");
        T.eq(0, cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes", "--no-moddy", "--minecraft-dir", mc.toString()));
        T.contains(out(), "NOTE: your mods folder has Moddy (moddingfromamod-1.0.0+mc1.21.8.jar), but this invitation leaves it out");
    }

    public void testATamperedConfigRecordIsRefused() throws Exception {
        host();
        Map<String, Object> st = Json.map(Json.parse(Files.readString(State.path(d))));
        st.put("config", List.of(Json.obj("path", "../../evil", "kind", "file", "created", true, "sha256", null)));
        Files.writeString(State.path(d), Json.compact(st));
        T.raises(Refuse.class, "settings entry", () -> cli("uninstall", "--instance", d.toString(), "--yes"));
    }
}
