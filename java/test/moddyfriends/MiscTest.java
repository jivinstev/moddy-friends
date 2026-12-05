package moddyfriends;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The pieces around the core: the host list, the command line, the download cache, NeoForge's version checks, Java, the
 * Mojang stand-in the end-to-end harness uses, and the state files the Python installer wrote.
 */
public class MiscTest extends Case {
    public void testOnlyTheTrustedHostsAreReached() throws Exception {
        for (String ok : List.of("https://cdn.modrinth.com/data/x", "https://github.com/a/b/releases/download/t/f.jar",
                "https://api.mojang.com/users/profiles/minecraft/x", "https://maven.neoforged.net/releases/x",
                "https://textures.minecraft.net/texture/abc", "https://RESOURCES.download.minecraft.net/ab/abcd"))
            HttpNet.allowed(ok);
        for (String bad : List.of("http://cdn.modrinth.com/data/x", "https://example.com/x", "https://cdn.modrinth.com.evil.example/x",
                "https://user@github.com/x", "https://github.com:8443/x", "file:///etc/passwd", "ftp://github.com/x", "not a url"))
            T.raises(java.io.IOException.class, null, () -> HttpNet.allowed(bad));
    }

    public void testTheCommandLine() {
        Core.Args a = Cli.parse(new String[]{"host", "--name=Steve", "-y", "--worlds", "isle,arena", "--dry-run", "--no-moddy"}, new HashMap<>());
        T.eq(List.of("host", "Steve", "isle,arena", true, true, true), List.of(a.cmd, a.name, a.worlds, a.yes, a.dryRun, a.noModdy));
        T.eq("CODE", Cli.parse(new String[]{"join", "--yes", "CODE"}, new HashMap<>()).code);
        T.eq("-not-an-option", Cli.parse(new String[]{"join", "--", "-not-an-option"}, new HashMap<>()).code);
        for (String[] bad : new String[][]{{}, {"fly"}, {"join"}, {"join", "a", "b"}, {"host", "--name"}, {"host", "--nope"},
                {"repair", "--name", "x"}, {"invite"}, {"join", "c", "--instance", "x"}, {"host", "--yes=1"}})
            T.raises(Cli.Usage.class, null, () -> Cli.parse(bad, new HashMap<>()));
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        List<String> out = new ArrayList<>();
        T.eq(2, Cli.run(new String[]{"fly"}, w, null, out::add, ctx(roots), new PrintStream(err, true, StandardCharsets.UTF_8)));
        T.contains(err.toString(StandardCharsets.UTF_8), "invalid choice: 'fly'");
        err.reset();
        T.eq(1, Cli.run(new String[]{"invite", "--decode", "abc!def"}, w, null, out::add, ctx(roots),
                new PrintStream(err, true, StandardCharsets.UTF_8)));
        T.contains(err.toString(StandardCharsets.UTF_8), "moddy-friends: the invitation code has characters");
        Map<String, String> hidden = new HashMap<>();
        hidden.put("--bundle-dir", null);
        Cli.parse(new String[]{"join", "X", "--bundle-dir", "/b"}, hidden);
        T.eq("/b", hidden.get("--bundle-dir"));
    }

    public void testTheDownloadCacheIsCheckedAndReused() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Core.Context c = ctx(roots);
        c.cache = tmp.resolve("cache");
        Core.Args a = Cli.parse(new String[]{"host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"}, new HashMap<>());
        Cli.dispatch(a, w, new Ask(true, log::add, null), log::add, c);
        long downloads = w.calls.stream().filter(x -> x.startsWith("https://")).count();
        T.eq(4L, downloads);
        T.eq(4, Case.names(c.cache).size());
        Path e = World.curseforge(cf, "Second", "1.21.8", "21.8.57");
        Path tampered = c.cache.resolve(Case.names(c.cache).get(0));
        Files.writeString(tampered, "not what its name says");
        a = Cli.parse(new String[]{"host", "--instance", e.toString(), "--name", "exampleplayer", "--yes"}, new HashMap<>());
        log.clear();
        Cli.dispatch(a, w, new Ask(true, log::add, null), log::add, c);
        T.eq(5L, w.calls.stream().filter(x -> x.startsWith("https://")).count());     // only the tampered one again
        T.contains(out(), "from the download cache");
        for (Object fo : Json.list(State.read(e).get("files"))) {
            Map<String, Object> f = Json.map(fo);
            T.eq(f.get("sha256"), Files2.hashFile(e.resolve((String) f.get("path")), "sha256"));
        }
    }

    public void testNeoforgeVersionChecks() throws Exception {
        Path m = tmp.resolve("mc");
        for (String v : List.of("21.8.40", "21.8.57", "21.8.60", "21.1.200")) {
            Files.createDirectories(m.resolve("versions/neoforge-" + v));
            Files.writeString(m.resolve("versions/neoforge-" + v + "/neoforge-" + v + ".json"), "{}");
        }
        T.eq(null, Game.neoforgeInstalled(m, "21.8.57"));          // a version folder alone is an install that stopped
        for (String v : List.of("21.8.40", "21.8.57", "21.1.200")) {
            Files.createDirectories(m.resolve("libraries/net/neoforged/neoforge/" + v));
            Files.writeString(m.resolve("libraries/net/neoforged/neoforge/" + v + "/neoforge-" + v + "-client.jar"), "x");
        }
        T.eq("21.8.57", Game.neoforgeInstalled(m, "21.8.57"));
        Files.createDirectories(m.resolve("libraries/net/neoforged/minecraft-client-patched/21.8.60"));
        Files.writeString(m.resolve("libraries/net/neoforged/minecraft-client-patched/21.8.60/client.jar"), "x");
        T.eq("21.8.60", Game.neoforgeInstalled(m, "21.8.57"));
        T.eq(null, Game.neoforgeInstalled(m, "21.8.61"));
        T.eq(List.of(26L, 3L, 0L, 117L), Game.vkey("26.3.0.117-beta"));
    }

    public void testMojangRules() {
        Game.Plat linux = new Game.Plat("linux", "x86_64"), mac = new Game.Plat("osx", "arm64");
        T.eq("linux", linux.runtimeDir);
        T.eq("mac-os-arm64", mac.runtimeDir);
        List<Object> rules = List.of(Json.obj("action", "allow"), Json.obj("action", "disallow", "os", Json.obj("name", "osx")));
        T.check(Game.allowed(rules, linux), "linux allowed");
        T.check(!Game.allowed(rules, mac), "osx disallowed");
        T.check(!Game.allowed(List.of(Json.obj("action", "allow", "features", Json.obj("is_demo_user", true))), linux), "features never match");
        T.check(Game.allowed(null, mac), "no rules: allowed");
    }

    public void testARuntimeFileCannotLeaveItsFolder() {
        Path base = tmp.resolve("runtime");
        T.raises(java.io.IOException.class, null, () -> Game.safeChild(base, "../../evil"));
        T.raises(java.io.IOException.class, null, () -> Game.safeChild(base, "bin/../../evil"));
    }

    public void testJavaReleaseFiles() throws Exception {
        Path h = tmp.resolve("jdk");
        Files.createDirectories(h);
        Files.writeString(h.resolve("release"), "IMPLEMENTOR=\"x\"\nJAVA_VERSION=\"21.0.3\"\n");
        T.eq(21, JavaFinder.major(h));
        Files.writeString(h.resolve("release"), "JAVA_VERSION=\"1.8.0_51\"\n");
        T.eq(8, JavaFinder.major(h));
        T.eq(0, JavaFinder.major(tmp.resolve("none")));
        T.check(!JavaFinder.places().isEmpty(), "every OS has places to look");
    }

    public void testUsageExitsTwoAndHelpZero() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(err, true, StandardCharsets.UTF_8);
        T.eq(0, Cli.run(new String[]{"--help"}, w, null, log::add, ctx(roots), ps));
        T.eq(2, Cli.run(new String[]{"join"}, w, null, log::add, ctx(roots), ps));
        T.contains(err.toString(StandardCharsets.UTF_8), "required: code");
    }

    /**
     * State files written by the Python installer (friends.py, removed in F22; tests/fixtures/state/, written by it at its
     * last commit): the jar reads them, would write the same bytes back, and uninstalls what they record.
     */
    public void testTheJarReadsAStateFileThePythonInstallerWrote() throws Exception {
        for (String role : List.of("host", "guest")) {
            byte[] bytes = Files.readAllBytes(T.root().resolve("tests/fixtures/state/" + role + "-python.json"));
            String text = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");      // core.autocrlf
            Path d = tmp.resolve(role);
            Files.createDirectories(d.resolve("mods"));
            Files.writeString(State.path(d), text, StandardCharsets.UTF_8);
            Map<String, Object> s = State.read(d);
            T.eq(List.of(role, "2026-12-02.1", "1.21.8", "21.8.57", "1.0.9"),
                    List.of(s.get("role"), s.get("bundle"), s.get("mc"), s.get("neoforge"), s.get("moddy")));
            T.eq(text, State.serialize(s), role + ": the same bytes back");
            Files.write(d.resolve("mods").resolve("their-mod.jar"), World.jar("theirs", ""));
            T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
            T.eq(List.of("their-mod.jar"), Case.names(d.resolve("mods")));
            T.check(!Files.exists(State.path(d)), role + ": the state file is gone");
        }
    }

    /** The end-to-end harness's stand-in for Mojang's name lookup: loopback only, and its answers. */
    public void testTheMojangStandinIsLoopbackOnly() throws Exception {
        for (String bad : List.of("http://example.com:80", "https://127.0.0.1:8080", "http://127.0.0.1:80/x", "http://127.0.0.1",
                "http://localhost:80", "http://127.0.0.2:80"))
            T.raises(Refuse.class, "127.0.0.1:PORT", () -> new MojangStandin(w, bad));
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        T.eq(2, Cli.run(new String[]{"friends", "list", "--mojang-standin", "http://example.com:1"}, w, null, null, null,
                new PrintStream(err, true, StandardCharsets.UTF_8)));
        T.contains(err.toString(StandardCharsets.UTF_8), "--mojang-standin takes http://127.0.0.1:PORT and nothing else");
    }
}
