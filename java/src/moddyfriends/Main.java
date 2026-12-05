package moddyfriends;

import java.awt.GraphicsEnvironment;
import java.util.Set;
import javax.swing.SwingUtilities;

/**
 * {@code java -jar moddy-friends.jar}: with no arguments (or {@code gui}, or an invitation link or code) the window
 * opens; {@code join <code>} with nothing else opens the window at that invitation's confirmation (the paste line on
 * an invitation's page runs it); any other command, or {@code join} with {@code --yes} or another option, or no
 * display, runs on the command line (Cli), for scripts and tests.
 */
public final class Main {
    static final Set<String> COMMANDS = Set.of("host", "join", "solo", "repair", "uninstall", "invite", "friends", "java", "-h", "--help");

    private Main() {}

    /**
     * The invitation the window opens with ("" for none), or null: run {@code argv} on the command line. Nothing here
     * reads the code: the window checks it as untrusted text before anything is written.
     */
    static String windowFor(String[] argv, boolean headless) {
        if (argv.length == 0) return headless ? null : "";
        if (argv[0].equals("gui")) return headless ? null : argv.length == 2 ? argv[1] : argv.length == 1 ? "" : null;
        if (argv.length == 1 && !COMMANDS.contains(argv[0]) && !argv[0].startsWith("-")) return headless ? null : argv[0];
        if (argv.length == 2 && argv[0].equals("join") && !argv[1].startsWith("-") && !headless) return argv[1];
        return null;
    }

    public static void main(String[] argv) {
        boolean headless = GraphicsEnvironment.isHeadless();
        String code = windowFor(argv, headless);
        if (code == null) {
            boolean wanted = argv.length == 0 || argv[0].equals("gui")
                    || (argv.length == 1 && !COMMANDS.contains(argv[0]) && !argv[0].startsWith("-"));
            if (wanted) {
                System.err.println("moddy-friends: no display for the window here; run a command instead:\n" + Cli.USAGE);
                System.exit(2);
            }
            System.exit(Cli.main(argv));
        }
        SwingUtilities.invokeLater(() -> moddyfriends.ui.App.open(code.isEmpty() ? null : code));
    }
}
