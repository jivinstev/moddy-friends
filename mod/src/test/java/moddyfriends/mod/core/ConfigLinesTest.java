package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;
import static moddyfriends.mod.core.TestMain.throwsOf;
import static moddyfriends.mod.core.TestMain.yes;

public class ConfigLinesTest {
    static final String E4ALL = "# Whether to enable offline mode (...)\nofflineMode = true\n"
            + "# Whether the offline mode warning has already been shown to the user\nofflineWarningShown = false\n"
            + "welcomeShown = false\nhideDomainInChat = false\n";

    public void testE4allLockEditsOnlyItsLines() {
        String out = ConfigLines.e4allLock(E4ALL);
        eq(E4ALL.replace("offlineMode = true", "offlineMode = false").replace("welcomeShown = false", "welcomeShown = true")
                + "dialtonePlayerEnabled = true\ndialtoneHostEnabled = true\nvoiceP2PEnabled = true\n", out);
        eq(out, ConfigLines.e4allLock(out));                        // already right: unchanged
        yes(ConfigLines.e4allLock(out) == out, "unchanged text is the same object, so the caller skips the write");
    }

    public void testE4allLockMissingKeysAndFile() {
        eq("offlineMode = false\nwelcomeShown = true\ndialtonePlayerEnabled = true\ndialtoneHostEnabled = true\nvoiceP2PEnabled = true\n", ConfigLines.e4allLock(""));
        eq("useBroker = true\nofflineMode = false\nwelcomeShown = true\ndialtonePlayerEnabled = true\ndialtoneHostEnabled = true\nvoiceP2PEnabled = true\n", ConfigLines.e4allLock("useBroker = true\n"));
        eq("a = 1\r\nofflineMode = false\r\nwelcomeShown = true\r\ndialtonePlayerEnabled = true\ndialtoneHostEnabled = true\nvoiceP2PEnabled = true\n".replace("\n", "\r\n").replace("\r\r", "\r"),
                ConfigLines.e4allLock("a = 1\r\nofflineMode = true\r\n"));
        // an indented key (inside a table) or a longer key is not ours
        String t = "offlineModeX = true\n  offlineMode = true\nofflineMode=true\nwelcomeShown = true\n";
        eq("offlineModeX = true\n  offlineMode = true\nofflineMode=false\nwelcomeShown = true\ndialtonePlayerEnabled = true\ndialtoneHostEnabled = true\nvoiceP2PEnabled = true\n", ConfigLines.e4allLock(t));
    }

    /** e4all routes Simple Voice Chat through Dialtone only; a file with Dialtone or voice off gets them back on. */
    public void testE4allLockKeepsDialtoneAndVoiceOn() {
        String t = "dialtoneHostEnabled = true\n# c\ndialtonePlayerEnabled = false\nvoiceP2PEnabled = false\nofflineMode = false\nwelcomeShown = true\n";
        eq("dialtoneHostEnabled = true\n# c\ndialtonePlayerEnabled = true\nvoiceP2PEnabled = true\nofflineMode = false\nwelcomeShown = true\n",
                ConfigLines.e4allLock(t));
    }

    static final String AMP_CONF = "modpack: {\n  General: {\n    main: {\n"
            + "      exclude: [mods/gatec-carrier-1.21.8.jar, **/.*, \"**/*.{tmp,disabled,bak}\", kubejs/server_scripts/**]\n"
            + "    }\n    shaders: {\n      exclude: []\n    }\n  }\n}\n# exclude: [not, this]\nbind-port: -1\n";

    public void testAmpExcludeAddsToEveryList() {
        String out = ConfigLines.ampExclude(AMP_CONF, java.util.List.of(ConfigLines.OWN_JAR_GLOB));
        eq(AMP_CONF.replace("kubejs/server_scripts/**]", "kubejs/server_scripts/**, \"mods/moddyfriends*.jar\"]")
                .replace("exclude: []", "exclude: [\"mods/moddyfriends*.jar\"]"), out);
        yes(ConfigLines.ampExclude(out, java.util.List.of(ConfigLines.OWN_JAR_GLOB)) == out, "already there: the same text");
        // unquoted, as AutoModpack rewrites it, counts too; CRLF is kept
        String unq = "exclude: [mods/moddyfriends*.jar, x]\r\nexclude = [ a ]\r\n";
        eq("exclude: [mods/moddyfriends*.jar, x]\r\nexclude = [ a, \"mods/moddyfriends*.jar\"]\r\n",
                ConfigLines.ampExclude(unq, java.util.List.of(ConfigLines.OWN_JAR_GLOB)));
    }

    public void testAmpExcludeWithoutAOneLineList() {
        eq(null, ConfigLines.ampExclude("modpack: {\n  main: {\n    exclude: [\n      a\n    ]\n  }\n}\n", java.util.List.of("b")));
        eq(null, ConfigLines.ampExclude("bind-port: -1\n", java.util.List.of("b")));
        eq(null, ConfigLines.ampExclude(null, java.util.List.of("b")));
    }

    /** The installers' own cases (tests/fixtures/configs/amp-pin.json): the mod writes the pin the same way, byte for byte. */
    @SuppressWarnings("unchecked")
    public void testTheInstallersSharedPinCases() throws Exception {
        java.nio.file.Path f = java.nio.file.Path.of("..", "tests", "fixtures", "configs", "amp-pin.json");
        java.util.List<Object> cases = (java.util.List<Object>) Json.parse(java.nio.file.Files.readString(f));
        yes(!cases.isEmpty(), "the shared cases are there");
        for (Object o : cases) {
            java.util.Map<String, Object> c = (java.util.Map<String, Object>) o;
            eq(c.get("out"), ConfigLines.ampPin((String) c.get("in"), ConfigLines.OWN_MOD_ID));
        }
    }

    public void testAmpPinKeepsThisModInModsFolder() {
        String amp = "# AutoModpack configuration\nplay-music: true\n# mod ids that keep loading from this instance's own mods folder\npinned-mod-ids: []\n";
        String out = ConfigLines.ampPin(amp, ConfigLines.OWN_MOD_ID);
        eq(amp.replace("pinned-mod-ids: []", "pinned-mod-ids: [moddyfriends]"), out);
        yes(ConfigLines.ampPin(out, "moddyfriends") == out, "already there: the same text");
        eq("pinned-mod-ids: [ jei, moddyfriends]\r\nx: 1\r\n", ConfigLines.ampPin("pinned-mod-ids: [ jei ]\r\nx: 1\r\n", "moddyfriends"));
        String quoted = "pinned-mod-ids: [\"moddyfriends\", jei]\n";
        yes(ConfigLines.ampPin(quoted, "moddyfriends") == quoted, "quoted counts too");
        eq("pinned-mod-ids: [moddyfriends]\n", ConfigLines.ampPin(null, "moddyfriends"));     // no file yet
        eq("play-music: true\r\npinned-mod-ids: [moddyfriends]\r\n", ConfigLines.ampPin("play-music: true\r\n", "moddyfriends"));
        eq("a: 1\npinned-mod-ids: [moddyfriends]\n", ConfigLines.ampPin("a: 1", "moddyfriends"));
        eq(null, ConfigLines.ampPin("pinned-mod-ids: [\n  jei\n]\n", "moddyfriends"));     // several lines: left alone
        // a similar key is not the list
        eq("pinned-mod-ids-old: [x]\npinned-mod-ids: [moddyfriends]\n", ConfigLines.ampPin("pinned-mod-ids-old: [x]\n", "moddyfriends"));
    }

    /** F29: Moddy and the Moddy Worlds, read off the loaded mods. */
    public void testModdyModsAreModdyAndItsWorlds() {
        java.util.Map<String, java.util.List<String>> loaded = new java.util.LinkedHashMap<>();
        loaded.put("minecraft", java.util.List.of());
        loaded.put("moddingfromamod", java.util.List.of("minecraft", "neoforge"));
        loaded.put("moddyisle", java.util.List.of("moddingfromamod", "minecraft"));
        loaded.put("moddyarena", java.util.List.of("moddingfromamod", "minecraft"));
        loaded.put("moddyfriends", java.util.List.of("moddingfromamod", "e4all"));   // ours: its own rule, not a World
        loaded.put("moddyhelper", java.util.List.of("minecraft"));                   // a moddy* mod that does not need Moddy
        loaded.put("wishaddon", java.util.List.of("moddingfromamod"));               // builds on Moddy, not the installer's
        java.util.List<String> got = ConfigLines.moddyMods(loaded);
        eq(java.util.List.of("moddingfromamod", "moddyarena", "moddyisle"), got);
        eq(java.util.List.of("moddingfromamod"), ConfigLines.moddyMods(java.util.Map.of()));   // nothing readable: Moddy alone
        eq(java.util.List.of("mods/moddyfriends*.jar", "mods/moddingfromamod-*.jar", "mods/moddyarena-*.jar", "mods/moddyisle-*.jar"),
                ConfigLines.excludeGlobs(got));
        eq(java.util.List.of("moddyfriends", "moddingfromamod", "moddyarena", "moddyisle"), ConfigLines.pinIds(got));
    }

    /** What the installer writes (the shared fixtures) already has every exclusion and pin the mod would add. */
    public void testTheInstallersFilesNeedNothingFromTheMod() throws Exception {
        java.nio.file.Path fix = java.nio.file.Path.of("../tests/fixtures/configs");
        java.util.List<String> moddy = java.util.List.of("moddingfromamod", "moddyarena", "moddyisle");
        String server = java.nio.file.Files.readString(fix.resolve("server.conf"));
        yes(ConfigLines.ampExclude(server, ConfigLines.excludeGlobs(moddy)) == server, "server.conf: nothing to add");
        String client = java.nio.file.Files.readString(fix.resolve("client.conf"));
        yes(ConfigLines.ampPinAll(client, ConfigLines.pinIds(moddy)) == client, "client.conf: nothing to add");
    }

    public void testAmpPinAll() {
        eq("pinned-mod-ids: [moddyfriends, moddingfromamod]\n", ConfigLines.ampPinAll(null, java.util.List.of("moddyfriends", "moddingfromamod")));
        eq("pinned-mod-ids: [jei, moddyfriends, moddingfromamod]\r\n",
                ConfigLines.ampPinAll("pinned-mod-ids: [jei, moddyfriends]\r\n", java.util.List.of("moddyfriends", "moddingfromamod")));
        String same = "pinned-mod-ids: [moddingfromamod, moddyfriends]\n";
        yes(ConfigLines.ampPinAll(same, java.util.List.of("moddyfriends", "moddingfromamod")) == same, "already there: the same text");
        eq(null, ConfigLines.ampPinAll("pinned-mod-ids: [\n  jei\n]\n", java.util.List.of("moddyfriends")));
    }

    public void testAmpEndpoint() {
        String conf = "bind-port: -1\nadvertised-endpoint-host: \"\"\nadvertised-endpoint-port: -1\n"
                + "modpack: {\n  advertised-endpoint-host: inner\n}\n";
        String out = ConfigLines.ampEndpoint(conf, "word-word.ca.e4mc.link", 25565);
        eq("bind-port: -1\nadvertised-endpoint-host: \"word-word.ca.e4mc.link\"\nadvertised-endpoint-port: 25565\n"
                + "modpack: {\n  advertised-endpoint-host: inner\n}\n", out);
        eq("word-word.ca.e4mc.link", ConfigLines.get(out, "advertised-endpoint-host"));
        eq("25565", ConfigLines.get(out, "advertised-endpoint-port"));
        eq(out, ConfigLines.ampEndpoint(out, "word-word.ca.e4mc.link", 25565));
        throwsOf(IllegalArgumentException.class, () -> ConfigLines.ampEndpoint(conf, "a\"b", 1));
        throwsOf(IllegalArgumentException.class, () -> ConfigLines.ampEndpoint(conf, "a\nb: c", 1));
    }
}
