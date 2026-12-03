package moddyfriends;

/** {@code java -jar moddy-friends.jar [command ...]}: a command runs on the command line (Cli). */
public final class Main {
    private Main() {}

    public static void main(String[] argv) {
        System.exit(Cli.main(argv));
    }
}
