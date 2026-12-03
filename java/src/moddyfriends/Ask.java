package moddyfriends;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Questions, the same as player-install's Ask: on the terminal, and with --yes every question takes its default and
 * none is shown. The windowed installer asks its own way and passes an Ask whose answers are already chosen.
 */
public class Ask {
    public final boolean yes;
    private final Consumer<String> out;
    private final Function<String, String> in;

    public Ask(boolean yes, Consumer<String> out, Function<String, String> in) {
        this.yes = yes;
        this.out = out;
        this.in = in;
    }

    /** A terminal: stdin (or the console when stdin is a pipe from the bootstrap). */
    public static Ask terminal(boolean yes) {
        return new Ask(yes, System.out::println, Ask::readTerminal);
    }

    private static BufferedReader stdin;

    static synchronized String readTerminal(String prompt) {
        Console c = System.console();
        if (c != null) {
            String s = c.readLine("%s", prompt);
            if (s == null) throw new Refuse("stopped: nothing was written");
            return s;
        }
        System.out.print(prompt);
        System.out.flush();
        try {
            if (stdin == null) stdin = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
            String s = stdin.readLine();
            if (s == null) throw new Refuse("no terminal to ask on: run it in a terminal, or add --yes to take every default");
            return s;
        } catch (IOException e) {
            throw new Refuse("no terminal to ask on: run it in a terminal, or add --yes to take every default");
        }
    }

    public String read(String prompt) {
        return in.apply(prompt);
    }

    /** -> the chosen value. */
    public <T> T choose(String question, List<T> values, List<String> labels, int def) {
        if (yes || values.size() == 1) return values.get(def);
        out.accept(question);
        for (int k = 0; k < values.size(); k++) out.accept("  " + (k + 1) + ". " + labels.get(k) + (k == def ? "   (default)" : ""));
        while (true) {
            String a = read("Choose 1-" + values.size() + " [Enter = " + (def + 1) + ", q = quit]: ").strip().toLowerCase(Locale.ROOT);
            if (a.equals("q") || a.equals("quit")) throw new Refuse("stopped: nothing was written");
            if (a.isEmpty()) return values.get(def);
            if (a.matches("[0-9]{1,6}")) {
                int n = Integer.parseInt(a);
                if (n >= 1 && n <= values.size()) return values.get(n - 1);
            }
        }
    }

    public boolean confirm(String question, boolean def) {
        if (yes) return def;
        String a = read(question + " [" + (def ? "Y/n" : "y/N") + "]: ").strip().toLowerCase(Locale.ROOT);
        return a.isEmpty() ? def : a.equals("y") || a.equals("yes");
    }
}
