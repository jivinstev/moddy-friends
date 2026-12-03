package moddyfriends;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * A tiny test runner, so the build needs no test library: every public class named *Test in this package, every public
 * method named test*, each on a fresh instance. A method that throws {@link T.Skip} is counted as skipped (Python
 * absent, say). Exit 1 when anything failed.
 *
 * <pre>java -cp classes:test-classes moddyfriends.TestMain [ClassName[.method] ...]</pre>
 */
public final class TestMain {
    public static void main(String[] args) throws Exception {
        List<String> only = Arrays.asList(args);
        Path root = Path.of(TestMain.class.getProtectionDomain().getCodeSource().getLocation().toURI()).resolve("moddyfriends");
        List<String> classes = new ArrayList<>();
        try (var s = Files.list(root)) {
            s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith("Test.class") && !n.contains("$"))
                    .map(n -> n.substring(0, n.length() - 6)).sorted().forEach(classes::add);
        }
        int pass = 0, fail = 0, skip = 0;
        List<String> failed = new ArrayList<>();
        for (String cn : classes) {
            Class<?> c = Class.forName("moddyfriends." + cn);
            if (!Modifier.isPublic(c.getModifiers())) continue;
            Method[] ms = c.getMethods();
            Arrays.sort(ms, Comparator.comparing(Method::getName));
            for (Method m : ms) {
                if (!m.getName().startsWith("test") || m.getParameterCount() != 0) continue;
                String id = cn + "." + m.getName();
                if (!only.isEmpty() && !only.contains(cn) && !only.contains(id)) continue;
                long t0 = System.nanoTime();
                Object inst = c.getDeclaredConstructor().newInstance();
                try {
                    if (inst instanceof T.Fixture) ((T.Fixture) inst).setUp();
                    m.invoke(inst);
                    pass++;
                    System.out.printf("ok    %s (%d ms)%n", id, (System.nanoTime() - t0) / 1_000_000);
                } catch (InvocationTargetException e) {
                    Throwable x = e.getCause();
                    if (x instanceof T.Skip) {
                        skip++;
                        System.out.println("skip  " + id + ": " + x.getMessage());
                    } else {
                        fail++;
                        failed.add(id);
                        System.out.println("FAIL  " + id);
                        x.printStackTrace(System.out);
                    }
                } finally {
                    if (inst instanceof T.Fixture) ((T.Fixture) inst).tearDown();
                }
            }
        }
        System.out.printf("%n%d passed, %d failed, %d skipped%n", pass, fail, skip);
        for (String f : failed) System.out.println("  failed: " + f);
        System.exit(fail == 0 && pass > 0 ? 0 : 1);
    }
}
