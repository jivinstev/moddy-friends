package moddyfriends;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which Javas this machine already has, in the order the launch scripts (launchers/) try them -- never downloading one:
 * <ol>
 * <li>the official Minecraft Launcher's own runtimes ({@code runtime/java-runtime-*} in its folder; on Windows also the
 * Microsoft Store launcher's and the old installer's folders);</li>
 * <li>Prism Launcher's, CurseForge's and the Modrinth App's Javas;</li>
 * <li>JAVA_HOME, then the PATH.</li>
 * </ol>
 * The scripts do this search themselves (they must, to start the jar); this copy is for diagnostics:
 * {@code java -jar moddy-friends.jar java} prints what each would find.
 */
public final class JavaFinder {
    public static final int NEED = 21;

    private JavaFinder() {}

    /** A java executable, where it was found, and its feature version (0 when its release file does not say). */
    public static final class Found {
        public final Path exe;
        public final String where;
        public final int major;

        Found(Path exe, String where, int major) {
            this.exe = exe;
            this.where = where;
            this.major = major;
        }

        public boolean usable() {
            return major >= NEED;
        }

        @Override
        public String toString() {
            return (usable() ? "ok      " : major == 0 ? "unknown " : "too old ") + "Java " + (major == 0 ? "?" : major)
                    + "  " + where + "  " + exe;
        }
    }

    static Path home() {
        return Path.of(System.getProperty("user.home"));
    }

    static Path env(String k, Path dflt) {
        String v = System.getenv(k);
        return v != null && !v.isEmpty() ? Path.of(v) : dflt;
    }

    /** The folders that hold Java homes, in search order, each with a label. */
    public static List<Object[]> places() {
        List<Object[]> out = new ArrayList<>();
        Path h = home();
        if (Files2.isWindows()) {
            Path roaming = env("APPDATA", h.resolve("AppData/Roaming")), local = env("LOCALAPPDATA", h.resolve("AppData/Local"));
            out.add(new Object[]{"Minecraft Launcher", roaming.resolve(".minecraft/runtime")});
            out.add(new Object[]{"Minecraft Launcher (Microsoft Store)",
                    local.resolve("Packages/Microsoft.4297127D64EC6_8wekyb3d8bbwe/LocalCache/Local/runtime")});
            Path pf86 = env("ProgramFiles(x86)", Path.of("C:/Program Files (x86)"));
            out.add(new Object[]{"Minecraft Launcher (installer)", pf86.resolve("Minecraft Launcher/runtime")});
            out.add(new Object[]{"Prism Launcher", roaming.resolve("PrismLauncher/java")});
            out.add(new Object[]{"CurseForge", h.resolve("curseforge/minecraft/Install/runtime")});
            out.add(new Object[]{"Modrinth App", roaming.resolve("com.modrinth.theseus/meta/java_versions")});
        } else if (Files2.isMac()) {
            Path app = h.resolve("Library/Application Support");
            out.add(new Object[]{"Minecraft Launcher", app.resolve("minecraft/runtime")});
            out.add(new Object[]{"Prism Launcher", app.resolve("PrismLauncher/java")});
            out.add(new Object[]{"CurseForge", h.resolve("Documents/curseforge/minecraft/Install/runtime")});
            out.add(new Object[]{"Modrinth App", app.resolve("com.modrinth.theseus/meta/java_versions")});
        } else {
            Path share = env("XDG_DATA_HOME", h.resolve(".local/share"));
            out.add(new Object[]{"Minecraft Launcher", h.resolve(".minecraft/runtime")});
            out.add(new Object[]{"Prism Launcher", share.resolve("PrismLauncher/java")});
            out.add(new Object[]{"CurseForge", h.resolve("curseforge/minecraft/Install/runtime")});
            out.add(new Object[]{"Modrinth App", share.resolve("com.modrinth.theseus/meta/java_versions")});
        }
        return out;
    }

    /** Every Java found, in search order (newest first within one folder), the unusable ones too. */
    public static List<Found> find() {
        List<Found> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String exe = Files2.isWindows() ? "java.exe" : "java";
        for (Object[] p : places()) {
            List<Found> here = new ArrayList<>();
            walk((Path) p[1], 0, exe, (String) p[0], here);
            here.sort((a, b) -> Integer.compare(b.major, a.major));
            for (Found f : here) if (seen.add(Files2.sameKey(f.exe))) out.add(f);
        }
        String jh = System.getenv("JAVA_HOME");
        if (jh != null && !jh.isEmpty()) {
            Path e = Path.of(jh, "bin", exe);
            if (Files.isRegularFile(e) && seen.add(Files2.sameKey(e))) out.add(new Found(e, "JAVA_HOME", major(Path.of(jh))));
        }
        String path = System.getenv("PATH");
        for (String d : path == null ? new String[0] : path.split(java.io.File.pathSeparator)) {
            if (d.isEmpty()) continue;
            Path e = Path.of(d, exe);
            if (Files.isRegularFile(e) && seen.add(Files2.sameKey(e))) {
                Path real;
                try {
                    real = e.toRealPath();
                } catch (IOException x) {
                    real = e;
                }
                Path jhome = real.getParent() == null ? null : real.getParent().getParent();
                out.add(new Found(e, "PATH", jhome == null ? 0 : major(jhome)));
            }
        }
        return out;
    }

    /** The first usable Java, or null. */
    public static Found best() {
        for (Found f : find()) if (f.usable()) return f;
        return null;
    }

    private static void walk(Path dir, int depth, String exe, String label, List<Found> out) {
        if (depth > 6 || !Files.isDirectory(dir)) return;
        Path bin = dir.resolve("bin").resolve(exe);
        if (Files.isRegularFile(bin)) {
            out.add(new Found(bin, label, major(dir)));
            return;
        }
        for (Path c : Files2.children(dir)) if (Files.isDirectory(c)) walk(c, depth + 1, exe, label, out);
    }

    static final Pattern VERSION = Pattern.compile("(?m)^JAVA_VERSION=\"?(1\\.)?([0-9]+)");

    /** A Java home's feature version from its {@code release} file (21 for "21.0.3", 8 for "1.8.0_51"), else 0. */
    static int major(Path javaHome) {
        try {
            Matcher m = VERSION.matcher(Files2.readText(javaHome.resolve("release")));
            return m.find() ? Integer.parseInt(m.group(2)) : 0;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }
}
