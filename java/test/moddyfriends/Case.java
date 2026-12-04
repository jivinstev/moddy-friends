package moddyfriends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** tests/helpers.py's Case: a fake world, a fake .minecraft, the CLI run against both, its output kept. */
public abstract class Case extends T.Fixture {
    World w;
    Path mc, cf, pr, mr;
    List<Instances.Root> roots;
    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    final List<Object[]> gameCalls = new ArrayList<>();

    @Override
    public void setUp() throws Exception {
        super.setUp();
        w = new World(tmp);
        mc = tmp.resolve("dot-minecraft");
        cf = tmp.resolve("curseforge");
        pr = tmp.resolve("prism");
        mr = tmp.resolve("modrinth/profiles");
        for (Path d : List.of(mc, cf, pr, mr)) Files.createDirectories(d);
        roots = List.of(new Instances.Root("CurseForge", cf), new Instances.Root("Prism", pr), new Instances.Root("Modrinth App", mr));
    }

    String out() {
        synchronized (log) {
            return String.join("\n", log);
        }
    }

    Core.Context ctx(List<Instances.Root> r) {
        Core.Context c = new Core.Context();
        c.roots = r;
        c.bundles = w.store();
        c.checkLauncher = false;
        c.cache = null;
        c.game = (net, plat, mcdir, mcv, neo, dry, fb) -> {
            gameCalls.add(new Object[]{mcdir.toString(), mcv, neo, dry});
            return "neoforge-" + neo;
        };
        return c;
    }

    /** The command line, with --yes's Ask unless {@code answers} are given; a refusal is thrown. */
    int cli(List<Instances.Root> r, List<String> answers, String... argv) throws Exception {
        Map<String, String> hidden = new HashMap<>();
        hidden.put("--friends-file", null);                 // the tests' friends list
        Core.Args a = Cli.parse(argv, hidden);
        Ask ask;
        if (answers == null) ask = new Ask(a.yes, log::add, p -> {
            throw new AssertionError("asked " + p);
        });
        else {
            Iterator<String> it = answers.iterator();
            ask = new Ask(a.yes, log::add, p -> {
                log.add(p);
                return it.next();
            });
        }
        return Cli.dispatch(a, w, ask, log::add, ctx(r));
    }

    int cli(String... argv) throws Exception {
        return cli(roots, null, argv);
    }

    /** The invitation in the output's link. */
    Invite.Invitation invitation() {
        synchronized (log) {
            for (String l : log) if (l.contains(Invite.JOIN_URL)) return Invite.decode(l.strip());
        }
        throw new AssertionError("no invitation link in:\n" + out());
    }

    static List<String> names(Path dir) {
        List<String> n = new ArrayList<>();
        for (Path p : Files2.children(dir)) n.add(p.getFileName().toString());
        return n;
    }
}
