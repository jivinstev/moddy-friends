package moddyfriends;

import java.awt.GraphicsEnvironment;
import java.util.Set;
import javax.swing.SwingUtilities;

/**
 * {@code java -jar moddy-friends.jar}: with no arguments (or {@code gui}, or an invitation link or code) the window
 * opens; a command ({@code host}, {@code join}, ...) runs on the command line (Cli), for scripts and tests.
 */
public final class Main {
    static final Set<String> COMMANDS = Set.of("host", "join", "repair", "uninstall", "invite", "java", "-h", "--help");

    private Main() {}

    public static void main(String[] argv) {
        boolean gui = argv.length == 0 || argv[0].equals("gui") || (argv.length == 1 && !COMMANDS.contains(argv[0]) && !argv[0].startsWith("-"));
        if (!gui) System.exit(Cli.main(argv));
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("moddy-friends: no display for the window here; run a command instead:\n" + Cli.USAGE);
            System.exit(2);
        }
        String code = argv.length == 2 && argv[0].equals("gui") ? argv[1] : argv.length == 1 && !argv[0].equals("gui") ? argv[0] : null;
        SwingUtilities.invokeLater(() -> moddyfriends.ui.App.open(code));
    }
}
