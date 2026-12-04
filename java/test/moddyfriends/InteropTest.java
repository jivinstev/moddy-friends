package moddyfriends;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * The Java and Python installers are interchangeable: each writes the state file the other reads (the same bytes), and
 * each repairs and uninstalls what the other installed. Python runs friends.py itself, against the same fixtures, through
 * java/test/py_interop.py.
 */
public class InteropTest extends Case {
    Path fixtures;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        T.python();
        writeFixtures();
    }

    /** The fixtures friends.py reads: every blob of the fake world, the accounts, the bundles, the launcher roots. */
    void writeFixtures() throws Exception {
        Path blobs = tmp.resolve("blobs");
        Files.createDirectories(blobs);
        Map<String, Object> files = Json.obj();
        int n = 0;
        for (Map.Entry<String, byte[]> e : w.blobs.entrySet()) {
            Path p = blobs.resolve("blob" + n++);
            Files.write(p, e.getValue());
            files.put(e.getKey(), p.toString());
        }
        List<Object> r = new ArrayList<>();
        for (Instances.Root x : roots) r.add(List.of(x.launcher, x.dir.toString()));
        fixtures = tmp.resolve("fixtures.json");
        Files.writeString(fixtures, Json.compact(Json.obj("blobs", files, "accounts", Json.obj("exampleplayer", w.accounts.get("exampleplayer")),
                "bundle_dir", w.bundleDir.toString(), "roots", r)), StandardCharsets.UTF_8);
    }

    /** friends.py with these arguments; -> its output, after checking its exit status. */
    String python(int want, String... argv) throws Exception {
        List<String> a = new ArrayList<>(List.of(T.root().resolve("java/test/py_interop.py").toString(), fixtures.toString()));
        a.addAll(List.of(argv));
        Object[] r = T.py(null, a.toArray(new String[0]));
        T.eq(want, r[0], (String) r[1]);
        return (String) r[1];
    }

    /** Python's state.write of the state Java wrote gives the same bytes; and the other way round. */
    public void testTheStateFileIsTheSameBytesFromEitherTool() throws Exception {
        Path d = World.curseforge(cf, "Pack One", "1.21.8", "21.8.57");
        Files.write(d.resolve("mods/voicechat-old.jar"), World.jar("voicechat", "# old"));
        T.eq(0, cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes", "--worlds", "isle"));
        byte[] java = Files.readAllBytes(State.path(d));
        Object[] r = T.py(null, "-c", "import sys, pathlib\nsys.path.insert(0, '.')\nfrom moddy_friends import state as S\n"
                + "src, dst = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])\nS.write(dst, S.read(src))\n", d.toString(), tmp.resolve("py").toString());
        T.eq(0, r[0], (String) r[1]);
        T.check(Arrays.equals(java, Files.readAllBytes(State.path(tmp.resolve("py")))), "Python rewrites Java's state file unchanged");

        Path e = World.curseforge(cf, "Other", "1.21.8", "21.8.57");
        Files.write(e.resolve("mods/e4all-old.jar"), World.jar("e4all", "# old"));
        python(0, "host", "--instance", e.toString(), "--name", "exampleplayer", "--yes", "--worlds", "isle");
        byte[] py = Files.readAllBytes(State.path(e));
        State.write(tmp.resolve("java"), State.read(e));
        T.check(Arrays.equals(py, Files.readAllBytes(State.path(tmp.resolve("java")))), "Java rewrites Python's state file unchanged");
    }

    /** Both tools host the same instance the same way: the same files, the same record, the same invitation. */
    public void testBothToolsHostAlike() throws Exception {
        Path a = World.curseforge(cf, "A", "1.21.8", "21.8.57"), b = World.curseforge(cf, "B", "1.21.8", "21.8.57");
        for (Path d : List.of(a, b)) {
            Files.write(d.resolve("mods/voicechat-old.jar"), World.jar("voicechat", "# old"));
            Files.write(d.resolve("mods/other.jar"), World.jar("other", ""));
        }
        cli("host", "--instance", a.toString(), "--name", "exampleplayer", "--yes", "--worlds", "isle");
        String pyOut = python(0, "host", "--instance", b.toString(), "--name", "exampleplayer", "--yes", "--worlds", "isle");
        T.eq(Case.names(a.resolve("mods")), Case.names(b.resolve("mods")));
        T.eq(Case.names(a.resolve("mods-replaced")), Case.names(b.resolve("mods-replaced")));
        T.eq(Files.readString(State.path(a)), Files.readString(State.path(b)));
        String link = null;
        for (String l : pyOut.split("\n")) if (l.contains(Invite.JOIN_URL)) link = l.strip();
        T.eq(Invite.link(Invite.encode(invitation())), link);
    }

    public void testJavaHostsThenPythonRepairsAndUninstalls() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        byte[] old = World.jar("voicechat", "# old");
        Files.write(d.resolve("mods/voicechat-old.jar"), old);
        cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes");
        Files.delete(d.resolve("mods/e4all-1.21.8.jar"));
        T.contains(python(0, "repair", "--instance", d.toString(), "--yes"), "Repaired.");
        T.check(Files.isRegularFile(d.resolve("mods/e4all-1.21.8.jar")), "Python put it back");
        T.contains(python(0, "uninstall", "--instance", d.toString(), "--yes"), "put back voicechat-old.jar");
        T.eq(List.of("voicechat-old.jar"), Case.names(d.resolve("mods")));
        T.check(Arrays.equals(old, Files.readAllBytes(d.resolve("mods/voicechat-old.jar"))), "the same jar");
    }

    public void testPythonHostsThenJavaRepairsAndUninstalls() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        byte[] old = World.jar("e4all", "# old");
        Files.write(d.resolve("mods/e4all-old.jar"), old);
        python(0, "host", "--instance", d.toString(), "--name", "exampleplayer", "--yes", "--worlds", "isle");
        Files.writeString(d.resolve("mods/moddyisle-0.1.7+mc1.21.8.jar"), "broken");
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.contains(out(), "1 file(s) missing or changed: moddyisle-0.1.7+mc1.21.8.jar");
        log.clear();
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.contains(out(), "put back e4all-old.jar (from mods-replaced/)");
        T.eq(List.of("e4all-old.jar"), Case.names(d.resolve("mods")));
    }

    public void testAGuestOfOneToolIsRepairedByTheOther() throws Exception {
        Files.writeString(mc.resolve("launcher_profiles.json"), "{\"profiles\": {}, \"settings\": {}, \"version\": 3}");
        String code = w.code("worlds", List.of("isle"));
        T.eq(0, cli("join", code, "--yes", "--minecraft-dir", mc.toString()));
        Path d = mc.resolve("instances/moddy-friends-exampleplayer-1.21.8");
        Files.delete(d.resolve("mods/voicechat-1.21.8.jar"));
        T.contains(python(0, "join", code, "--yes", "--minecraft-dir", mc.toString()), "already installed: this run repairs it");
        T.check(Files.isRegularFile(d.resolve("mods/voicechat-1.21.8.jar")), "Python's join repaired Java's guest");
        Files.delete(d.resolve("mods/e4all-1.21.8.jar"));
        log.clear();
        T.eq(0, cli("join", code, "--yes", "--minecraft-dir", mc.toString()));
        T.contains(out(), "already installed: this run repairs it");
        T.check(Files.isRegularFile(d.resolve("mods/e4all-1.21.8.jar")), "and Java's join repairs it back");
        T.contains(python(0, "uninstall", "--instance", d.toString(), "--yes"), "The launcher profile stays");
    }

    /**
     * An interim bundle (F21): both tools install Moddy Friends from this repository's release the same way (the same
     * files, the same state file), and each repairs and uninstalls the other's.
     */
    public void testAnInterimHostOfOneToolIsRepairedByTheOther() throws Exception {
        w.makeInterim(true);
        writeFixtures();
        String jar = "moddyfriends-0.1.0+mc1.21.8.jar";
        Path a = World.curseforge(cf, "A", "1.21.8", "21.8.57"), b = World.curseforge(cf, "B", "1.21.8", "21.8.57");
        T.eq(0, cli("host", "--instance", a.toString(), "--name", "exampleplayer", "--yes"));
        T.contains(python(0, "host", "--instance", b.toString(), "--name", "exampleplayer", "--yes"),
                "NOTE: Moddy Friends 0.1.0 is a pre-release: bundle 2026-12-02.1 is an interim one");
        T.eq(Case.names(a.resolve("mods")), Case.names(b.resolve("mods")));
        T.check(Case.names(a.resolve("mods")).contains(jar), "Moddy Friends installed");
        T.eq(Files.readString(State.path(a)), Files.readString(State.path(b)));
        Files.delete(a.resolve("mods").resolve(jar));
        T.contains(python(0, "repair", "--instance", a.toString(), "--yes"), "Repaired.");
        T.check(Arrays.equals(w.friendsJar, Files.readAllBytes(a.resolve("mods").resolve(jar))), "Python put Java's back");
        Files.writeString(b.resolve("mods").resolve(jar), "broken");
        T.eq(0, cli("repair", "--instance", b.toString(), "--yes"));
        T.check(Arrays.equals(w.friendsJar, Files.readAllBytes(b.resolve("mods").resolve(jar))), "Java put Python's back");
        T.contains(python(0, "uninstall", "--instance", a.toString(), "--yes"), "Uninstalled.");
        T.eq(0, cli("uninstall", "--instance", b.toString(), "--yes"));
        T.eq(List.of(), Case.names(a.resolve("mods")));
        T.eq(List.of(), Case.names(b.resolve("mods")));
    }

    /** The host's settings Java wrote: Python repairs e4all's Online Mode and AutoModpack's file, then removes them. */
    public void testJavasHostSettingsAreRepairedAndUninstalledByPython() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        T.eq(0, cli("host", "--instance", d.toString(), "--name", "exampleplayer", "--yes"));
        Path toml = d.resolve(Configs.E4ALL), amp = d.resolve(Configs.AMP);
        T.eq(Configs.E4ALL_NEW, Files.readString(toml));
        T.eq(Configs.AMP_NEW, Files.readString(amp));
        Files.writeString(toml, Configs.E4ALL_NEW.replace("offlineMode = false", "offlineMode = true"));
        Files.delete(amp);
        python(0, "repair", "--instance", d.toString(), "--yes");
        T.eq(Configs.E4ALL_NEW, Files.readString(toml));
        T.eq(Configs.AMP_NEW, Files.readString(amp));
        python(0, "uninstall", "--instance", d.toString(), "--yes");
        T.check(!Files.exists(toml) && !Files.exists(amp), "Python removed the settings files Java made, unchanged");
    }

    /** One friends list, either tool: Java adds, Python lists and rewrites it byte for byte, Python removes, Java lists. */
    public void testTheFriendsListIsSharedByBothTools() throws Exception {
        Path f = tmp.resolve("data/moddy-friends/friends.json");
        T.eq(0, cli("friends", "add", "exampleplayer", "--friends-file", f.toString()));
        T.contains(out(), "Added ExamplePlayer to your friends.");
        byte[] java = Files.readAllBytes(f);
        String listed = python(0, "friends", "list", "--friends-file", f.toString()).replace("\r\n", "\n");   // Python on Windows prints CRLF
        T.contains(listed, "Your friends (1): only they can join the games you host.\n  ExamplePlayer  " + World.UUID);
        Object[] r = T.py(null, "-c", "import sys, pathlib\nsys.path.insert(0, '.')\nfrom moddy_friends import friendlist as FL\n"
                + "p = pathlib.Path(sys.argv[1])\nFL.write(p, FL.read(p))\n", f.toString());
        T.eq(0, r[0], (String) r[1]);
        T.check(Arrays.equals(java, Files.readAllBytes(f)), "Python rewrites Java's friends list unchanged");
        T.contains(python(0, "friends", "remove", "EXAMPLEPLAYER", "--friends-file", f.toString()),
                "Removed ExamplePlayer from your friends.");
        log.clear();
        T.eq(0, cli("friends", "list", "--friends-file", f.toString()));
        T.contains(out(), "Your friends list is empty");
    }
}
