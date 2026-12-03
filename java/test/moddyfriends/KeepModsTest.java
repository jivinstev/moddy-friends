package moddyfriends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Keep your mods (F12): the host's other mods on a fake Modrinth, a v2 invitation, join (tests/test_keep_mods.py). */
public class KeepModsTest extends Case {
    Path inst;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        inst = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Files.writeString(mc.resolve("launcher_profiles.json"), "{\"profiles\": {}}");
    }

    void put(String name, byte[] data) throws Exception {
        Files.write(inst.resolve("mods").resolve(name), data);
    }

    int host(String... extra) throws Exception {
        List<String> a = new ArrayList<>(List.of("host", "--instance", inst.toString(), "--name", "exampleplayer", "--yes",
                "--minecraft-dir", mc.toString()));
        a.addAll(List.of(extra));
        return cli(roots, null, a.toArray(new String[0]));
    }

    int join(String code) throws Exception {
        return cli(roots, null, "join", code, "--yes", "--minecraft-dir", mc.toString());
    }

    Path dir() {
        return mc.resolve("instances/moddy-friends-exampleplayer-1.21.8");
    }

    List<String> jars() {
        List<String> out = new ArrayList<>();
        for (String n : Case.names(dir().resolve("mods"))) if (n.endsWith(".jar")) out.add(n);
        return out;
    }

    List<Object> fileKeys() {
        List<Object> k = new ArrayList<>();
        for (Object f : Json.list(State.read(dir()).get("files"))) k.add(Json.map(f).get("key"));
        return k;
    }

    public void testMatchedUnmatchedServerOnlyDisabled() throws Exception {
        put("sodium.jar", w.addMod(1, "sodium", "1.21.8", "Sodium", "required", List.of("neoforge"), null, List.of(), null));
        put("jei.jar", w.addMod(2, "jei", "1.21.8", "Just Enough Items", "required", List.of("neoforge"), null, List.of(), null));
        put("serverthing.jar", w.addMod(3, "serverthing", "1.21.8", "Server Thing", "unsupported", List.of("neoforge"), null, List.of(), null));
        put("homemade.jar", World.jar("homemade", "displayName=\"My Homemade Mod\"\n"));
        put("nameless.jar", World.jar("nameless", ""));
        put("fabriconly.jar", w.addMod(4, "fabriconly", "1.21.8", "Fabric Only", "required", List.of("fabric"), null, List.of(), null));
        put("oldversion.jar", w.addMod(5, "oldversion", "1.21.6", "Old Label", "required", List.of("neoforge"), null, List.of(), null));
        put("off.jar.disabled", w.addMod(6, "off"));
        T.eq(0, host());
        Invite.Invitation inv = invitation();
        T.eq(2, inv.version());
        T.eq(List.of("VER00001", "VER00002", "VER00005"), inv.mods);
        String out = out();
        T.contains(out, "Your friends get your 3 other mods too (from Modrinth):\n  + Just Enough Items\n"
                + "  + Old Label (listed for 1.21.6)\n  + Sodium");
        T.contains(out, "Not shared, server-only on Modrinth: Server Thing.");
        T.contains(out, "These 2 mods aren't on Modrinth, so your friends need to add them themselves:\n  - My Homemade Mod\n  - nameless.jar");
        T.contains(out, "This 1 mod is on Modrinth, but not as a NeoForge download, so your friends need to add it themselves:\n  - fabriconly.jar");
        T.eq(List.of("VER00001", "VER00002", "VER00005"), State.read(inst).get("mods"));
        T.eq(Json.obj("VER00005", "listed for 1.21.6"), State.read(inst).get("mod_notes"));
        List<String> mr = new ArrayList<>();
        for (String c : w.calls) if (c.startsWith("modrinth:")) mr.add(c);
        T.eq(List.of("modrinth:version_files", "modrinth:projects"), mr);
    }

    public void testTheHostIsWarnedOfADependencyThatIsNotShared() throws Exception {
        w.addMod(9, "lib", "1.21.8", "Some Library", "required", List.of("neoforge"), null, List.of(), null);
        put("jei.jar", w.addMod(2, "jei", "1.21.8", "Just Enough Items", "required", List.of("neoforge"), null, List.of(
                Json.obj("project_id", "PRJ00009", "version_id", null, "dependency_type", "required"),
                Json.obj("project_id", "PRJ00001", "version_id", null, "dependency_type", "required"),
                Json.obj("project_id", "PRJ00008", "version_id", null, "dependency_type", "optional")), null));
        put("sodium.jar", w.addMod(1, "sodium", "1.21.8", "Sodium", "required", List.of("neoforge"), null, List.of(), null));
        String ess = Modrinth.projectOf((String) Json.map(Json.map(Json.map(Json.map(w.bundle.get("versions")).get("1.21.8"))
                .get("mods")).get("essential")).get("url"));
        put("addon.jar", w.addMod(3, "addon", "1.21.8", "Addon", "required", List.of("neoforge"), null, List.of(
                Json.obj("project_id", ess, "version_id", null, "dependency_type", "required")), null));
        T.eq(0, host());
        String out = out();
        T.contains(out, "NOTE: Just Enough Items needs Some Library, which is not in your link: your friends need to add it "
                + "themselves (or add it to your game and run host again).");
        T.eq(1, out.split("needs ", -1).length - 1);
        T.eq(List.of("VER00001", "VER00002", "VER00003"), invitation().mods);
    }

    public void testOurOwnJarsAreNotSharedAndNoOtherModsIsV1() throws Exception {
        T.eq(0, host("--worlds", "isle"));
        T.eq(1, invitation().version());
        T.check(!w.calls.contains("modrinth:version_files"), "Modrinth is not asked");
    }

    public void testDryRunSharesTooAndModrinthDownIsANote() throws Exception {
        put("sodium.jar", w.addMod(1, "sodium"));
        T.eq(0, host("--dry-run"));
        T.eq(List.of("VER00001"), invitation().mods);
        T.eq(null, State.read(inst));
        log.clear();
        w.modrinthDown = true;
        T.eq(0, host());
        T.eq(1, invitation().version());
        T.contains(out(), "Modrinth could not be reached");
    }

    public void testFitUnfitGoneAndDeps() throws Exception {
        w.addMod(1, "sodium", "1.21.8", "Sodium", "required", List.of("neoforge"), null, List.of(), "sodium neoforge [1.0].jar");
        w.addMod(2, "jei", "1.21.8", "Just Enough Items", "required", List.of("neoforge"), null, List.of(
                Json.obj("project_id", "PRJ00009", "version_id", null, "dependency_type", "required"),
                Json.obj("project_id", "PRJ00001", "version_id", null, "dependency_type", "required"),
                Json.obj("project_id", "PRJ00008", "version_id", null, "dependency_type", "optional")), null);
        w.addMod(3, "fabriconly", "1.21.8", "Fabric Only", "required", List.of("fabric"), null, List.of(), null);
        w.addMod(9, "lib", "1.21.8", "Some Library", "required", List.of("neoforge"), null, List.of(), null);
        w.addMod(5, "oldlabel", "1.21.6", "Old Label", "required", List.of("neoforge"), null, List.of(), null);
        T.eq(0, join(w.code("mods", List.of("VER00001", "VER00002", "VER00003", "VER00004", "VER00005"))));
        T.eq(List.of("essential-1.21.8.jar", "jei-2.jar", "moddingfromamod-1.0.9+mc1.21.8.jar", "oldlabel-5.jar",
                "sodium_neoforge__1.0_.jar", "voicechat-1.21.8.jar"), jars());
        String out = out();
        T.contains(out, "ExamplePlayer's other mods: 3 of 5 from Modrinth:\n  + Sodium\n  + Just Enough Items\n"
                + "  + Old Label (listed for 1.21.6)");
        T.contains(out, "NOTE: Fabric Only: Modrinth does not list this version for NeoForge, so it is skipped");
        T.contains(out, "NOTE: mod VER00004: Modrinth no longer has it, so it is skipped");
        T.contains(out, "NOTE: Just Enough Items needs Some Library, which is not in ExamplePlayer's list: it is not added automatically");
        Map<String, Object> st = State.read(dir());
        T.eq(List.of("VER00001", "VER00002", "VER00003", "VER00004", "VER00005"), st.get("mods"));
        T.eq(Json.obj("VER00005", "listed for 1.21.6"), st.get("mod_notes"));
        T.check(fileKeys().contains("mod-VER00001") && fileKeys().contains("mod-VER00002"), "shared mods recorded");
        int versions = 0;
        for (String c : w.calls) {
            if (c.equals("modrinth:versions")) versions++;
            T.check(c.startsWith("https://cdn.modrinth.com/") || c.startsWith("https://github.com/") || c.startsWith("modrinth:"),
                    "only Modrinth's CDN and API, and the bundle's GitHub: " + c);
        }
        T.eq(1, versions);
    }

    public void testABadHashSkipsThatModOnly() throws Exception {
        w.addMod(1, "sodium");
        w.addMod(2, "jei");
        Map<String, Object> f = Json.map(Json.list(w.mrVersions.get("VER00002").get("files")).get(0));
        w.blobs.put((String) f.get("url"), World.jar("tampered", ""));
        T.eq(0, join(w.code("mods", List.of("VER00001", "VER00002"))));
        T.check(jars().contains("sodium-1.jar") && !jars().contains("jei-2.jar"), "only the bad one is skipped");
        T.contains(out(), "skipped jei-2.jar: its sha512 does not match the one Modrinth gives");
        T.check(!fileKeys().contains("mod-VER00002"), "a skipped mod is not recorded");
    }

    public void testTheHostsListChangesThenRepairAndUninstall() throws Exception {
        w.addMod(1, "sodium");
        w.addMod(2, "jei");
        w.addMod(3, "emi");
        T.eq(0, join(w.code("mods", List.of("VER00001", "VER00002"))));
        Files.write(dir().resolve("mods/my-own.jar"), World.jar("mine", ""));
        log.clear();
        T.eq(0, join(w.code("mods", List.of("VER00002", "VER00003"))));
        T.eq(List.of("emi-3.jar", "essential-1.21.8.jar", "jei-2.jar", "moddingfromamod-1.0.9+mc1.21.8.jar", "my-own.jar",
                "voicechat-1.21.8.jar"), jars());
        T.check(Files.isRegularFile(dir().resolve("mods-removed-moddy-friends/sodium-1.jar")), "the old one moved out");
        T.contains(out(), "moved sodium-1.jar to mods-removed-moddy-friends/");
        Files.delete(dir().resolve("mods/emi-3.jar"));
        T.eq(0, cli("repair", "--instance", dir().toString(), "--yes"));
        T.check(jars().contains("emi-3.jar"), "repair puts a shared mod back");
        T.eq(0, cli("uninstall", "--instance", dir().toString(), "--yes"));
        T.eq(List.of("my-own.jar"), jars());
    }

    public void testModrinthDownKeepsWhatWasInstalled() throws Exception {
        w.addMod(1, "sodium");
        String code = w.code("mods", List.of("VER00001"));
        T.eq(0, join(code));
        w.modrinthDown = true;
        log.clear();
        T.eq(0, join(code));
        T.check(jars().contains("sodium-1.jar"), "kept");
        T.contains(out(), "Modrinth could not be reached");
        T.check(fileKeys().contains("mod-VER00001"), "still recorded");
    }

    public void testListedNote() {
        T.eq(null, Modrinth.listedNote(Json.obj("game_versions", List.of("1.21.6", "1.21.8")), "1.21.8"));
        T.eq("listed for 1.21.6", Modrinth.listedNote(Json.obj("game_versions", List.of("1.21.6")), "1.21.8"));
        T.eq("listed for 1.21.6, 1.21.9, 1.21.10 and older", Modrinth.listedNote(Json.obj("game_versions",
                List.of("1.21.10", "1.21.9", "1.21.6", "1.21.5")), "1.21.8"));
        T.eq("listed for other Minecraft versions", Modrinth.listedNote(Json.obj("game_versions", List.of("25w02a")), "1.21.8"));
    }

    public void testAHashMismatchOrALoaderMismatchIsStillRefused() throws Exception {
        w.addMod(1, "fab", "1.21.8", null, "required", List.of("fabric"), null, List.of(), null);
        w.addMod(2, "bad", "1.21.6", null, "required", List.of("neoforge"), null, List.of(), null);
        Map<String, Object> f = Json.map(Json.list(w.mrVersions.get("VER00002").get("files")).get(0));
        w.blobs.put((String) f.get("url"), World.jar("tampered", ""));
        T.eq(0, join(w.code("mods", List.of("VER00001", "VER00002"))));
        T.check(!jars().contains("fab-1.jar") && !jars().contains("bad-2.jar"), "neither is installed");
        T.contains(out(), "does not list this version for NeoForge");
        T.contains(out(), "skipped bad-2.jar: its sha512 does not match the one Modrinth gives");
    }

    public void testLocalName() {
        T.eq("a_b_1_.jar", Modrinth.localName("a b(1).jar"));
        T.eq(null, Modrinth.localName("x.zip"));
        T.eq(null, Modrinth.localName(".jar"));
        T.eq(null, Modrinth.localName(null));
    }
}
