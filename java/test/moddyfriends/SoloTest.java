package moddyfriends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Just Moddy ({@code solo}, #22): NeoForge and Moddy only, in a new launcher profile "Moddy", in a fake .minecraft with
 * the NeoForge step faked; and how it lives beside Play with friends on the same computer (tests/test_solo.py).
 */
public class SoloTest extends Case {
    static final List<String> MULTIPLAYER = List.of("e4all", "voicechat", "automodpack", "moddyfriends");
    Path lp;
    Map<String, Object> b;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        w.makeInterim(true);             // Play with friends: 1.21.8 only (F21)
        b = w.makeSolo();                // Just Moddy: 1.21.8, 1.21.10 and 26.3
        lp = mc.resolve("launcher_profiles.json");
        Files.writeString(lp, Json.prettyInOrder(Json.obj("profiles", Json.obj("mine", Json.obj("name", "Mine",
                "lastVersionId", "1.21.8", "type", "custom")), "settings", Json.obj("x", 1L), "version", 3L)));
    }

    int solo(String... extra) throws Exception {
        List<String> a = new ArrayList<>(List.of("solo", "--yes", "--minecraft-dir", mc.toString()));
        a.addAll(List.of(extra));
        return cli(roots, null, a.toArray(new String[0]));
    }

    Path dir(String v) {
        return mc.resolve("instances").resolve("moddy-solo-" + v);
    }

    static Map<String, byte[]> contents(Path d) throws Exception {
        Map<String, byte[]> m = new TreeMap<>();
        for (Path p : Files2.children(d)) m.put(p.getFileName().toString(), Files.readAllBytes(p));
        return m;
    }

    static boolean same(Map<String, byte[]> a, Map<String, byte[]> c) {
        if (!a.keySet().equals(c.keySet())) return false;
        for (String k : a.keySet()) if (!Arrays.equals(a.get(k), c.get(k))) return false;
        return true;
    }

    public void testJustModdyOnAVersionOnlyItSupportsWritesNoMultiplayerJar() throws Exception {
        T.eq(0, solo("--mc", "1.21.10"));
        Path d = dir("1.21.10");
        List<String> names = Case.names(d.resolve("mods"));
        T.eq(List.of("moddingfromamod-1.0.9+mc1.21.10.jar"), names);
        for (String n : names) for (String k : MULTIPLAYER) T.check(!n.startsWith(k), n);
        synchronized (w.calls) {
            for (String c : w.calls) T.check(!c.contains("cdn.modrinth.com") && !c.contains("moddy-friends/releases")
                    && !c.startsWith("mojang:"), "no multiplayer download or name check: " + c);
        }
        T.eq(1, gameCalls.size());
        T.eq(List.of(mc.toString(), "1.21.10", "21.10.64", false), Arrays.asList(gameCalls.get(0)));
        Map<String, Object> l = Json.map(Json.parse(Files.readString(lp)));
        Map<String, Object> p = Json.map(Json.map(l.get("profiles")).get("moddy-solo-1.21.10"));
        T.eq(List.of("Moddy", "neoforge-21.10.64", d.toString()), List.of(p.get("name"), p.get("lastVersionId"), p.get("gameDir")));
        T.eq(Json.obj("name", "Mine", "lastVersionId", "1.21.8", "type", "custom"), Json.map(l.get("profiles")).get("mine"));
        T.eq(Json.obj("x", 1L), l.get("settings"));
        Map<String, Object> st = State.read(d);
        T.eq(List.of("solo", "2026-12-02.1", "1.21.10", "21.10.64", "1.0.9", "moddy-solo-1.21.10", List.of()),
                List.of(st.get("role"), st.get("bundle"), st.get("mc"), st.get("neoforge"), st.get("moddy"), st.get("profile"),
                        st.get("config")));
        T.check(!st.containsKey("host"), "no host");
        T.check(!Files.exists(d.resolve("config")) && !Files.exists(d.resolve("automodpack")), "no settings files");
        T.contains(out(), "Just Moddy: Minecraft 1.21.10, NeoForge 21.10.64, Moddy 1.0.9");
        T.contains(out(), "no multiplayer mods");
        T.contains(out(), "pick the profile \"Moddy\"");
        T.notContains(out(), "pre-release");
    }

    public void testTheDefaultVersionAndThePickersWords() throws Exception {
        T.eq(0, cli(roots, List.of("", "y"), "solo", "--minecraft-dir", mc.toString()));
        String out = out();
        T.contains(out, "Which Minecraft version?");
        T.contains(out, "1. Minecraft 1.21.8 (NeoForge 21.8.57, Moddy 1.0.9) -- also Play with friends   (default)");
        T.contains(out, "2. Minecraft 26.3 (NeoForge 26.3.0.117, Moddy 1.0.9) -- Just Moddy only: Moddy Friends is not "
                + "released for this version yet");
        T.contains(out, "3. Minecraft 1.21.10");
        T.check(Files.isDirectory(dir("1.21.8")), "Enter took the default: the version friends also have");
        T.eq("1.21.8", Bundle.soloDefault(b));
        T.eq(List.of("1.21.8", "26.3", "1.21.10"), Core.soloOrder(b));
    }

    public void testAVersionWithoutAFullModdyReleaseIsRefused() throws Exception {
        T.raises(Refuse.class, "Just Moddy is not offered for Minecraft 1.21.1: bundle 2026-12-02.1 pins no full Moddy release "
                + "for it. Just Moddy is offered for 1.21.8, 1.21.10, 26.3.", () -> solo("--mc", "1.21.1"));
        T.eq(0, gameCalls.size());
        T.check(!Files.exists(mc.resolve("instances")), "nothing written");
    }

    public void testDryRunWritesNothing() throws Exception {
        T.eq(0, solo("--mc", "26.3", "--dry-run"));
        T.eq(List.of(mc.toString(), "26.3", "26.3.0.117", true), Arrays.asList(gameCalls.get(0)));
        T.check(!Files.exists(mc.resolve("instances")), "nothing written");
    }

    public void testAFolderWeDidNotMakeOrOfAnotherKindIsRefused() throws Exception {
        Files.createDirectories(dir("26.3").resolve("saves"));
        T.raises(Refuse.class, "not made by this installer", () -> solo("--mc", "26.3"));
        Path d = dir("1.21.10");
        State.write(d, Json.obj("role", "guest", "bundle", "2026-12-02.1", "mc", "1.21.10", "neoforge", "21.10.64",
                "files", new ArrayList<Object>()));
        T.raises(Refuse.class, "belongs to another install", () -> solo("--mc", "1.21.10"));
    }

    public void testRerunRepairAndUninstallCoverIt() throws Exception {
        solo("--mc", "1.21.10");
        Path d = dir("1.21.10"), jar = d.resolve("mods").resolve("moddingfromamod-1.0.9+mc1.21.10.jar");
        byte[] good = Files.readAllBytes(jar);
        Files.delete(jar);
        log.clear();
        T.eq(0, solo("--mc", "1.21.10"));
        T.contains(out(), "already installed: this run repairs it");
        T.check(Arrays.equals(good, Files.readAllBytes(jar)), "put back");
        Files.write(jar, "broken".getBytes());
        Files.write(d.resolve("mods").resolve("their-mod.jar"), World.jar("theirs", ""));
        Files.createDirectories(d.resolve("saves").resolve("My World"));
        log.clear();
        T.eq(0, cli(List.of(), null, "repair", "--minecraft-dir", mc.toString(), "--yes"));
        T.contains(out(), "1 file(s) missing or changed: moddingfromamod-1.0.9+mc1.21.10.jar");
        T.check(Arrays.equals(good, Files.readAllBytes(jar)), "repaired");
        log.clear();
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.eq(List.of("their-mod.jar"), Case.names(d.resolve("mods")));
        T.check(Files.isDirectory(d.resolve("saves").resolve("My World")), "the world stays");
        T.contains(out(), "delete \"Moddy\" in the Minecraft Launcher");
        T.check(!Files.exists(State.path(d)), "the state file is gone");
    }

    public void testPlayWithFriendsLaterInstallsAlongsideAndLeavesJustModdyAsItIs() throws Exception {
        solo("--mc", "1.21.8");
        Path d = dir("1.21.8");
        Map<String, byte[]> before = contents(d.resolve("mods"));
        byte[] stateBefore = Files.readAllBytes(State.path(d));
        Path game = World.curseforge(tmp.resolve("cf"), "Pack", "1.21.8", "21.8.57");
        List<Instances.Root> r = List.of(new Instances.Root("CurseForge", tmp.resolve("cf")));
        log.clear();
        T.eq(0, cli(r, null, "host", "--minecraft-dir", mc.toString(), "--name", "exampleplayer", "--yes"));
        T.contains(out(), "  - Moddy  (Minecraft Launcher");
        T.contains(out(), "your Just Moddy profile: it stays as it is (Play with friends goes into another game)");
        T.eq("host", State.read(game).get("role"));
        T.raises(Refuse.class, "is your Just Moddy profile", () -> cli(r, null, "host", "--instance", d.toString(),
                "--minecraft-dir", mc.toString(), "--name", "exampleplayer", "--yes"));
        T.eq(0, cli(r, null, "join", w.code(), "--yes", "--minecraft-dir", mc.toString()));
        Map<String, Object> l = Json.map(Json.parse(Files.readString(lp)));
        T.eq(List.of("mine", "moddy-friends-exampleplayer-1.21.8", "moddy-solo-1.21.8"),
                new ArrayList<>(new java.util.TreeSet<>(Json.map(l.get("profiles")).keySet())));
        T.check(same(before, contents(d.resolve("mods"))), "Just Moddy's jars untouched");
        T.check(Arrays.equals(stateBefore, Files.readAllBytes(State.path(d))), "Just Moddy's record untouched");
        T.eq(0, solo("--mc", "26.3"));
        T.eq("host", State.read(game).get("role"));
    }

    public void testAnOlderBundleWithoutSoloOffersItsFullModdyVersions() throws Exception {
        b.remove("solo");
        w.writeBundle();
        T.raises(Refuse.class, "offered for 1.21.8.", () -> solo("--mc", "1.21.10"));
        T.eq(0, solo());
        T.check(Files.isDirectory(dir("1.21.8")), "the newest full-Moddy version");
    }

    public void testHostSaysJustModdyOnlyAndPointsToSolo() throws Exception {
        Path d = World.curseforge(tmp.resolve("cf"), "Newer", "1.21.10", "21.10.64");
        String m = T.raises(Refuse.class, "which is not supported: Moddy Friends is not released for this version yet",
                () -> cli(List.of(), null, "host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"));
        T.contains(m, "Just Moddy works on Minecraft 1.21.10: solo --mc 1.21.10");
        Instances.Instance i = new Instances.Instance("CurseForge", "Newer", d, "1.21.10", "21.10.64", null);
        T.contains(Core.describe(b, i), "-- Just Moddy only: Moddy Friends is not released for this version yet");
    }
}
