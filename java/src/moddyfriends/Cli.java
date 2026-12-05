package moddyfriends;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The command line:
 *
 * <pre>
 * java -jar moddy-friends.jar host [--instance DIR | --new-game [--mc VERSION]] [--name NAME] [--no-moddy]
 *                                  [--worlds isle,arena] [--bundle ID] [--minecraft-dir DIR] [--yes] [--dry-run]
 * java -jar moddy-friends.jar join &lt;code or link&gt; [--minecraft-dir DIR] [--yes] [--dry-run]
 * java -jar moddy-friends.jar solo [--mc VERSION] [--bundle ID] [--minecraft-dir DIR] [--yes] [--dry-run]
 * java -jar moddy-friends.jar repair [--instance DIR] [--minecraft-dir DIR] [--yes] [--dry-run]
 * java -jar moddy-friends.jar uninstall [--instance DIR] [--minecraft-dir DIR] [--yes] [--dry-run]
 * java -jar moddy-friends.jar invite --decode &lt;code or link&gt;
 * java -jar moddy-friends.jar friends list | add NAME | remove NAME
 * java -jar moddy-friends.jar java          which Javas this machine has, in the order the launchers try them
 * </pre>
 *
 * Exit 0 = done (or, with --dry-run, planned); 1 = refused or failed, with the reason; 2 = usage.
 */
public final class Cli {
    private Cli() {}

    public static final String USAGE = String.join("\n",
            "usage: moddy-friends <command> [options]",
            "",
            "  host       add the pinned multiplayer mods (e4all, Simple Voice Chat, AutoModpack) and Moddy to one of your",
            "             NeoForge instances (or, with none, to a new game made for you: a launcher profile \"Play with",
            "             friends\"), set e4all's Online Mode on and what AutoModpack sends, and print an invitation link",
            "             [--instance DIR | --new-game [--mc VERSION]] [--name NAME] [--no-moddy] [--worlds isle,arena]",
            "  join       make a new, separate Minecraft Launcher profile \"Play with <host>\" with the host's Minecraft,",
            "             NeoForge and the mods that connect it (AutoModpack brings the rest): join <code or link>",
            "  solo       Just Moddy: make a new, separate Minecraft Launcher profile \"Moddy\" with NeoForge and Moddy",
            "             only (no multiplayer mods)                         [--mc VERSION] [--bundle ID]",
            "  repair     put back any file this installer installed that is missing or changed   [--instance DIR]",
            "  uninstall  move this installer's files out of an instance                           [--instance DIR]",
            "  invite     print what an invitation says: invite --decode <code or link>",
            "  friends    your friends list (only they can join the games you host): friends list | add NAME | remove NAME",
            "  java       list the Javas on this machine, in the order the launch scripts try them",
            "",
            "  every command: [--minecraft-dir DIR] [--yes|-y] [--dry-run]",
            "With no command, the window opens.");

    static final class Usage extends RuntimeException {
        Usage(String m) {
            super(m);
        }
    }

    /** argparse's rules: options anywhere, --opt VALUE or --opt=VALUE, unknown options refused. */
    public static Core.Args parse(String[] argv, Map<String, String> hidden) {
        if (argv.length == 0) throw new Usage("a command is required");
        Core.Args a = new Core.Args();
        a.cmd = argv[0];
        Set<String> valued, flags;
        switch (a.cmd) {
            case "host": valued = Set.of("--instance", "--minecraft-dir", "--name", "--worlds", "--bundle", "--mc");
                flags = Set.of("--yes", "-y", "--dry-run", "--no-moddy", "--new-game"); break;
            case "join": valued = Set.of("--minecraft-dir"); flags = Set.of("--yes", "-y", "--dry-run"); break;
            case "solo": valued = Set.of("--mc", "--bundle", "--minecraft-dir"); flags = Set.of("--yes", "-y", "--dry-run"); break;
            case "repair": case "uninstall": valued = Set.of("--instance", "--minecraft-dir");
                flags = Set.of("--yes", "-y", "--dry-run"); break;
            case "invite": valued = Set.of("--decode"); flags = Set.of(); break;
            case "java": case "friends": valued = Set.of(); flags = Set.of(); break;
            case "-h": case "--help": throw new Usage("");
            default: throw new Usage("invalid choice: '" + a.cmd + "'");
        }
        List<String> pos = new ArrayList<>();
        boolean onlyPos = false;
        for (int k = 1; k < argv.length; k++) {
            String t = argv[k];
            if (onlyPos || !t.startsWith("-") || t.equals("-")) {
                pos.add(t);
                continue;
            }
            if (t.equals("--")) {
                onlyPos = true;
                continue;
            }
            if (t.equals("-h") || t.equals("--help")) throw new Usage("");
            String opt = t, val = null;
            int eq = t.indexOf('=');
            if (t.startsWith("--") && eq > 0) {
                opt = t.substring(0, eq);
                val = t.substring(eq + 1);
            }
            if (valued.contains(opt) || hidden.containsKey(opt)) {
                if (val == null) {
                    if (k + 1 >= argv.length) throw new Usage("argument " + opt + ": expected one argument");
                    val = argv[++k];
                }
                if (hidden.containsKey(opt)) {
                    hidden.put(opt, val);
                    continue;
                }
                switch (opt) {
                    case "--instance": a.instance = val; break;
                    case "--minecraft-dir": a.minecraftDir = val; break;
                    case "--name": a.name = val; break;
                    case "--worlds": a.worlds = val; break;
                    case "--bundle": a.bundle = val; break;
                    case "--decode": a.decode = val; break;
                    case "--mc": a.mc = val; break;
                    default: break;
                }
            } else if (flags.contains(opt) && val == null) {
                switch (opt) {
                    case "--yes": case "-y": a.yes = true; break;
                    case "--dry-run": a.dryRun = true; break;
                    case "--no-moddy": a.noModdy = true; break;
                    case "--new-game": a.newGame = true; break;
                    default: break;
                }
            } else throw new Usage("unrecognized arguments: " + t);
        }
        if (a.cmd.equals("friends")) {
            if (pos.isEmpty()) throw new Usage("the following arguments are required: action");
            if (!List.of("list", "add", "remove").contains(pos.get(0)))
                throw new Usage("argument action: invalid choice: '" + pos.get(0) + "' (choose from 'list', 'add', 'remove')");
            if (pos.size() > 2) throw new Usage("unrecognized arguments: " + String.join(" ", pos.subList(2, pos.size())));
            a.action = pos.get(0);
            a.who = pos.size() > 1 ? pos.get(1) : null;
            a.friendsFile = hidden.get("--friends-file");
            return a;
        }
        if (a.cmd.equals("join")) {
            if (pos.size() != 1) throw new Usage(pos.isEmpty() ? "the following arguments are required: code"
                    : "unrecognized arguments: " + String.join(" ", pos.subList(1, pos.size())));
            a.code = pos.get(0);
        } else if (!pos.isEmpty()) throw new Usage("unrecognized arguments: " + String.join(" ", pos));
        if (a.cmd.equals("invite") && a.decode == null) throw new Usage("the following arguments are required: --decode");
        return a;
    }

    /** Runs one command. {@code ctx} and {@code net} are the test seams; null means the real ones. */
    public static int run(String[] argv, Net net, Ask ask, Feedback fb, Core.Context ctx, PrintStream err) {
        Map<String, String> hidden = new java.util.HashMap<>();
        hidden.put("--bundle-dir", null);          // the tests' bundles (default: the ones inside the jar)
        hidden.put("--friends-file", null);        // the tests' friends list (default: this computer user's)
        hidden.put("--mojang-standin", null);      // the e2e tests' name check, on 127.0.0.1 only (MojangStandin)
        Core.Args a;
        try {
            a = parse(argv, hidden);
        } catch (Usage u) {
            err.println(USAGE);
            if (!u.getMessage().isEmpty()) err.println("moddy-friends: error: " + u.getMessage());
            return u.getMessage().isEmpty() ? 0 : 2;
        }
        if (ctx == null) ctx = new Core.Context();
        if (hidden.get("--bundle-dir") != null) ctx.bundles = Bundle.folder(Path.of(hidden.get("--bundle-dir")));
        if (net == null) net = new HttpNet();
        if (hidden.get("--mojang-standin") != null) {
            try {
                net = new MojangStandin(net, hidden.get("--mojang-standin"));
            } catch (Refuse e) {
                err.println("moddy-friends: " + e.getMessage());
                return 2;
            }
        }
        if (ask == null) ask = new Ask(a.yes, fb::log, Ask::readTerminal);
        try {
            return dispatch(a, net, ask, fb, ctx);
        } catch (Refuse.Cancelled e) {
            err.println("\nmoddy-friends: stopped");
            return 1;
        } catch (Refuse e) {
            err.println("moddy-friends: " + e.getMessage());
            return 1;
        } catch (IOException e) {
            err.println("moddy-friends: " + e.getMessage());
            return 1;
        }
    }

    /** One parsed command; a refusal is thrown (the tests read it), not printed. */
    public static int dispatch(Core.Args a, Net net, Ask ask, Feedback fb, Core.Context ctx) throws IOException {
        switch (a.cmd) {
            case "invite":
                fb.log(Json.prettyInOrder(Invite.decode(a.decode).toMap()));
                return 0;
            case "java":
                for (JavaFinder.Found f : JavaFinder.find()) fb.log(f.toString());
                return 0;
            case "host": return Core.host(a, net, ask, fb, ctx);
            case "join": return Core.join(a, net, ask, fb, ctx);
            case "solo": return Core.solo(a, net, ask, fb, ctx);
            case "repair": return Core.repair(a, net, ask, fb, ctx);
            case "uninstall": return Core.uninstall(a, net, ask, fb, ctx);
            case "friends": return Core.friends(a, net, fb);
            default: return 2;
        }
    }

    public static int main(String[] argv) {
        return run(argv, null, null, Feedback.of(System.out::println), null, System.err);
    }
}
