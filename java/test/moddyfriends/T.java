package moddyfriends;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** Assertions, temporary folders and the Python seam the tests share. */
public final class T {
    private T() {}

    /** A test that cannot run here (no Python on this machine, say): counted apart from passes and failures. */
    public static final class Skip extends RuntimeException {
        public Skip(String why) {
            super(why);
        }
    }

    /** A test class with a temporary folder, made before each test and removed after it. */
    public abstract static class Fixture {
        public Path tmp;

        public void setUp() throws Exception {
            tmp = Files.createTempDirectory("moddy-friends-test-").toRealPath();
        }

        public void tearDown() {
            rmtree(tmp);
        }
    }

    public static void rmtree(Path p) {
        if (p == null || !Files.exists(p)) return;
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : s.sorted(Comparator.reverseOrder()).toList()) {
                x.toFile().setWritable(true);
                Files.deleteIfExists(x);
            }
        } catch (IOException e) {
            // a leftover temp folder is not a test failure
        }
    }

    public static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError(what);
    }

    public static void eq(Object want, Object got) {
        if (!Objects.equals(want, got)) throw new AssertionError("want <" + want + ">\n got <" + got + ">");
    }

    public static void eq(Object want, Object got, String what) {
        if (!Objects.equals(want, got)) throw new AssertionError(what + ": want <" + want + ">\n got <" + got + ">");
    }

    public static void contains(String hay, String needle) {
        if (hay == null || !hay.contains(needle)) throw new AssertionError("<" + needle + "> not in:\n" + hay);
    }

    public static void notContains(String hay, String needle) {
        if (hay != null && hay.contains(needle)) throw new AssertionError("<" + needle + "> unexpectedly in:\n" + hay);
    }

    public interface Body {
        void run() throws Exception;
    }

    /** Runs {@code b}, which must throw a {@code type} whose message contains {@code words}. -> the message. */
    public static String raises(Class<? extends Throwable> type, String words, Body b) {
        try {
            b.run();
        } catch (Throwable t) {
            if (!type.isInstance(t)) throw new AssertionError("want " + type.getSimpleName() + ", got " + t, t);
            if (words != null && (t.getMessage() == null || !t.getMessage().contains(words)))
                throw new AssertionError("<" + words + "> not in the message: " + t.getMessage());
            return t.getMessage();
        }
        throw new AssertionError("want " + type.getSimpleName() + (words == null ? "" : " (" + words + ")") + ", nothing thrown");
    }

    // ── Python, for the tests that check the two tools against each other ─────────────────────────────────────────

    static String python;

    /** A Python 3.9+ on this machine, or a Skip. */
    public static String python() {
        if (python != null) return python;
        for (String c : new String[]{"python3", "python"}) {
            try {
                Process p = new ProcessBuilder(c, "-c", "import sys; print(sys.version_info >= (3, 9))").redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0 && out.equals("True")) return python = c;
            } catch (IOException | InterruptedException e) {
                // try the next name
            }
        }
        throw new Skip("no Python 3.9+ here (the cross-tool checks need the Python installer)");
    }

    /** The repository's root (the tests run from it: java java/Build.java test). */
    public static Path root() {
        Path p = Path.of(".").toAbsolutePath().normalize();
        while (p != null && !Files.isRegularFile(p.resolve("friends.py"))) p = p.getParent();
        if (p == null) throw new AssertionError("run the tests from the repository");
        return p;
    }

    /** Runs Python with {@code args} and {@code stdin}; -> {exit code, output}. */
    public static Object[] py(String stdin, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add(python());
        cmd.add("-I");                    // -I ignores PYTHONIOENCODING: -X utf8 makes stdin and stdout UTF-8 everywhere
        cmd.add("-X");
        cmd.add("utf8");
        List<String> rest = new ArrayList<>(List.of(args));
        Path script = null;
        if (!rest.isEmpty() && rest.get(0).equals("-c")) {
            // a multi-line -c script does not survive Windows' argument quoting: run it from a file
            script = Files.createTempFile("moddy-friends-test-", ".py");
            Files.writeString(script, rest.get(1), StandardCharsets.UTF_8);
            rest.set(0, script.toString());
            rest.remove(1);
        }
        cmd.addAll(rest);
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(root().toFile()).redirectErrorStream(true);
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        pb.environment().put("PYTHONDONTWRITEBYTECODE", "1");
        Process p = pb.start();
        Thread w = new Thread(() -> {
            try (var o = p.getOutputStream()) {
                if (stdin != null) o.write(stdin.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                // python closed its input
            }
        });
        w.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        p.getInputStream().transferTo(out);
        p.waitFor(300, TimeUnit.SECONDS);
        w.join();
        if (script != null) Files.deleteIfExists(script);
        return new Object[]{p.exitValue(), out.toString(StandardCharsets.UTF_8)};
    }
}
