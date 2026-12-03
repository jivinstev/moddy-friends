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
        Files.write(e.resolve("mods/Essential-old.jar"), World.jar("essential", "# old"));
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
        Files.delete(d.resolve("mods/essential-1.21.8.jar"));
        T.contains(python(0, "repair", "--instance", d.toString(), "--yes"), "Repaired.");
        T.check(Files.isRegularFile(d.resolve("mods/essential-1.21.8.jar")), "Python put it back");
        T.contains(python(0, "uninstall", "--instance", d.toString(), "--yes"), "put back voicechat-old.jar");
        T.eq(List.of("voicechat-old.jar"), Case.names(d.resolve("mods")));
        T.check(Arrays.equals(old, Files.readAllBytes(d.resolve("mods/voicechat-old.jar"))), "the same jar");
    }

    public void testPythonHostsThenJavaRepairsAndUninstalls() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        byte[] old = World.jar("essential", "# old");
        Files.write(d.resolve("mods/Essential-old.jar"), old);
        python(0, "host", "--instance", d.toString(), "--name", "exampleplayer", "--yes", "--worlds", "isle");
        Files.writeString(d.resolve("mods/moddyisle-0.1.7+mc1.21.8.jar"), "broken");
        T.eq(0, cli("repair", "--instance", d.toString(), "--yes"));
        T.contains(out(), "1 file(s) missing or changed: moddyisle-0.1.7+mc1.21.8.jar");
        log.clear();
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.contains(out(), "put back Essential-old.jar (from mods-replaced/)");
        T.eq(List.of("Essential-old.jar"), Case.names(d.resolve("mods")));
    }

    public void testAGuestOfOneToolIsRepairedByTheOther() throws Exception {
        Files.writeString(mc.resolve("launcher_profiles.json"), "{\"profiles\": {}, \"settings\": {}, \"version\": 3}");
        String code = w.code("worlds", List.of("isle"));
        T.eq(0, cli("join", code, "--yes", "--minecraft-dir", mc.toString()));
        Path d = mc.resolve("instances/moddy-friends-exampleplayer-1.21.8");
        Files.delete(d.resolve("mods/voicechat-1.21.8.jar"));
        T.contains(python(0, "join", code, "--yes", "--minecraft-dir", mc.toString()), "already installed: this run repairs it");
        T.check(Files.isRegularFile(d.resolve("mods/voicechat-1.21.8.jar")), "Python's join repaired Java's guest");
        Files.delete(d.resolve("mods/essential-1.21.8.jar"));
        log.clear();
        T.eq(0, cli("join", code, "--yes", "--minecraft-dir", mc.toString()));
        T.contains(out(), "already installed: this run repairs it");
        T.check(Files.isRegularFile(d.resolve("mods/essential-1.21.8.jar")), "and Java's join repairs it back");
        T.contains(python(0, "uninstall", "--instance", d.toString(), "--yes"), "The launcher profile stays");
    }

    /** A guest with the host's other mods (F12), made by Java: Python repairs a shared mod and uninstalls them all. */
    public void testAGuestsSharedModsAreRepairedAndUninstalledByPython() throws Exception {
        w.addMod(1, "sodium");
        w.addMod(2, "jei");
        writeFixtures();
        Files.writeString(mc.resolve("launcher_profiles.json"), "{\"profiles\": {}, \"settings\": {}, \"version\": 3}");
        T.eq(0, cli("join", w.code("mods", List.of("VER00001", "VER00002")), "--yes", "--minecraft-dir", mc.toString()));
        Path d = mc.resolve("instances/moddy-friends-exampleplayer-1.21.8");
        Files.delete(d.resolve("mods/jei-2.jar"));
        T.contains(python(0, "repair", "--instance", d.toString(), "--yes"), "jei-2.jar");
        T.check(Files.isRegularFile(d.resolve("mods/jei-2.jar")), "Python put the shared mod back");
        python(0, "uninstall", "--instance", d.toString(), "--yes");
        T.check(Files.isRegularFile(d.resolve("mods-removed-moddy-friends/sodium-1.jar")), "and moved it out on uninstall");
        T.eq(List.of(), Case.names(d.resolve("mods")));
    }
}
