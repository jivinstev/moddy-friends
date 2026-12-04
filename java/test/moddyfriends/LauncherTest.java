package moddyfriends;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Both scripts that start the installer on a Java the computer already has -- the launch script (launchers/: on this
 * system moddy-friends.sh, or on Windows "Moddy Friends.cmd") and the paste line (bootstrap/install.sh, or on Windows
 * install.ps1, stamped as a release stamps it) -- find it in the order launchers/java-places.txt gives, and skip one
 * too old: run against made-up launcher folders in a temporary home, asking which Java they would use
 * (MODDY_FRIENDS_WHICH_JAVA=1). Then the paste line for real, with this Java placed where the Minecraft Launcher keeps
 * its own and a small jar that records how it was started: no command opens the window (javaw on Windows, the Dock's
 * name on macOS), a command runs the jar, and a jar whose sha256 is not the stamped one never runs.
 */
public class LauncherTest extends T.Fixture {
    static final boolean WIN = Files2.isWindows();
    static final String TAG = "v0.0.0-test";

    enum Script { LAUNCHER, PASTE_LINE }

    Path home() {
        return tmp.resolve("home");
    }

    /** A made-up Java home: bin/java (the real one, linked or copied) and a release file saying {@code version}. */
    Path javaHome(Path dir, String version) throws IOException {
        Files.createDirectories(dir.resolve("bin"));
        Path real = Game.selfJava();
        String exe = WIN ? "java.exe" : "java";
        if (WIN) Files.copy(real, dir.resolve("bin").resolve(exe));
        else Files.createSymbolicLink(dir.resolve("bin").resolve(exe), real.toRealPath());
        Files.writeString(dir.resolve("release"), "IMPLEMENTOR=\"test\"\nJAVA_VERSION=\"" + version + "\"\n");
        return dir;
    }

    /** This Java, runnable from {@code dir}: on Windows its whole home, hard-linked (copied where links fail). */
    Path runnableJavaHome(Path dir) throws IOException {
        if (!WIN) return javaHome(dir, String.valueOf(Runtime.version().feature()) + ".0.1");
        Path real = Game.selfJava().getParent().getParent();
        try (Stream<Path> s = Files.walk(real)) {
            for (Path p : s.toList()) {
                Path d = dir.resolve(real.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(d);
                else {
                    try {
                        Files.createLink(d, p);
                    } catch (IOException | UnsupportedOperationException e) {
                        Files.copy(p, d);
                    }
                }
            }
        }
        return dir;
    }

    /** Where the Minecraft Launcher keeps a runtime, in its real layout on each system. */
    Path minecraftRuntime() {
        Path h = home();
        if (WIN) return h.resolve("AppData/Roaming/.minecraft/runtime/java-runtime-delta/windows-x64/java-runtime-delta");
        if (Files2.isMac())
            return h.resolve("Library/Application Support/minecraft/runtime/java-runtime-delta/mac-os-arm64/java-runtime-delta/jre.bundle/Contents/Home");
        return h.resolve(".minecraft/runtime/java-runtime-delta/linux/java-runtime-delta");
    }

    Path prismJava(String name) {
        Path h = home();
        if (WIN) return h.resolve("AppData/Roaming/PrismLauncher/java/" + name);
        if (Files2.isMac()) return h.resolve("Library/Application Support/PrismLauncher/java/" + name);
        return h.resolve(".local/share/PrismLauncher/java/" + name);
    }

    static String sha256(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    /** The paste line for this system, stamped the way tools/release-bundle.py stamps it (no portable-Python pins). */
    Path pasteLine(String jarSha) throws IOException {
        String name = WIN ? "install.ps1" : "install.sh";
        String text = Files.readString(T.root().resolve("bootstrap").resolve(name), StandardCharsets.UTF_8)
                .replace("\r\n", "\n").replace("@JAR_SHA@", jarSha).replace("@TAG@", TAG)
                .replace("@SHA@", "0".repeat(64)).replace("@PYTHON_PINS@", "");
        Path p = tmp.resolve("release").resolve(name);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
        return p;
    }

    /** -> the process running {@code script} with {@code args}, in the temporary home. */
    ProcessBuilder start(Script script, Path pasteLine, List<String> args) {
        Path launchers = T.root().resolve("launchers");
        List<String> cmd = new ArrayList<>();
        if (script == Script.LAUNCHER) {
            if (WIN) cmd.addAll(List.of("cmd.exe", "/c", "call", launchers.resolve("Moddy Friends.cmd").toString()));
            else cmd.addAll(List.of("sh", launchers.resolve("moddy-friends.sh").toString()));
            cmd.addAll(args);
        } else if (WIN) {
            StringBuilder a = new StringBuilder();
            for (String x : args) a.append(" '").append(x.replace("'", "''")).append('\'');
            // the paste form: & ([scriptblock]::Create(<the script's text>)) args
            cmd.addAll(List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command",
                    "& ([scriptblock]::Create([IO.File]::ReadAllText('" + pasteLine.toString().replace("'", "''") + "')))"
                            + a + "; exit $global:LASTEXITCODE"));
        } else {
            cmd.addAll(List.of("sh", pasteLine.toString()));
            cmd.addAll(args);
        }
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("HOME", home().toString());
        env.put("USERPROFILE", home().toString());
        env.put("APPDATA", home().resolve("AppData/Roaming").toString());
        env.put("LOCALAPPDATA", home().resolve("AppData/Local").toString());
        env.remove("XDG_DATA_HOME");
        env.remove("JAVA_HOME");
        env.remove("MODDY_FRIENDS_HOME");
        env.remove("JAVA_TOOL_OPTIONS");
        // CI runs the tests under PowerShell 7, whose module path hides Windows PowerShell's own modules
        env.keySet().removeIf(k -> k.equalsIgnoreCase("PSModulePath"));
        return pb;
    }

    /** -> {exit code, output}. */
    static Object[] run(ProcessBuilder pb) throws Exception {
        Process p = pb.start();
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        T.check(p.waitFor(180, TimeUnit.SECONDS), "the script finished");
        return new Object[]{p.exitValue(), out};
    }

    /** -> what the script says it would use. */
    String which(Script script, Path javaHomeEnv) throws Exception {
        ProcessBuilder pb = start(script, script == Script.PASTE_LINE ? pasteLine("") : null, List.of());
        pb.environment().put("MODDY_FRIENDS_WHICH_JAVA", "1");
        if (javaHomeEnv != null) pb.environment().put("JAVA_HOME", javaHomeEnv.toString());
        Object[] r = run(pb);
        T.eq(0, r[0], script + ": " + r[1]);
        return (String) r[1];
    }

    public void testTheMinecraftLaunchersJavaComesFirstAndAnOldOneIsSkipped() throws Exception {
        javaHome(prismJava("jdk-17"), "17.0.2");
        Path other = javaHome(tmp.resolve("jdk-25"), "25.0.1");
        for (Script s : Script.values()) {
            Path mcj = javaHome(minecraftRuntime(), "21.0.7");
            String out = which(s, other);
            T.contains(out, "the Minecraft Launcher");
            T.contains(out.replace('\\', '/'), "java-runtime-delta");
            T.rmtree(mcj);
            out = which(s, other);
            T.contains(out, "JAVA_HOME");                            // Prism's Java 17 is too old, so JAVA_HOME
            T.notContains(out, "jdk-17");
        }
    }

    public void testANewEnoughPrismJavaIsUsedBeforeJavaHome() throws Exception {
        javaHome(prismJava("jdk-21"), "21.0.5");
        Path other = javaHome(tmp.resolve("jdk-25"), "25.0.1");
        for (Script s : Script.values()) T.contains(which(s, other), "Prism Launcher");
    }

    public void testJavaFinderReadsTheOneSourceOfTheOrder() throws Exception {
        String file = Files.readString(T.root().resolve("launchers/java-places.txt"), StandardCharsets.UTF_8);
        T.eq(file.replace("\r\n", "\n"), JavaFinder.placesText().replace("\r\n", "\n"), "the jar carries launchers/java-places.txt");
        List<Object[]> here = JavaFinder.places();
        T.eq("the Minecraft Launcher", here.get(0)[0]);
        T.check(here.stream().anyMatch(p -> "Prism Launcher".equals(p[0])), "Prism is searched");
    }

    // -- the paste line, for real ---------------------------------------------------------------------------------

    /** A jar that writes how it was started (its program, its JVM options, its arguments) to $MODDY_TEST_REC. */
    Path recorderJar() throws Exception {
        Path src = tmp.resolve("rec-src/Rec.java"), classes = tmp.resolve("rec-classes");
        Files.createDirectories(src.getParent());
        Files.createDirectories(classes);
        Files.writeString(src, String.join("\n",
                "import java.nio.file.*;",
                "public class Rec {",
                "  public static void main(String[] a) throws Exception {",
                "    StringBuilder s = new StringBuilder();",
                "    s.append(\"exe=\").append(ProcessHandle.current().info().command().orElse(\"?\")).append('\\n');",
                "    for (String x : java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments())",
                "      s.append(\"jvm=\").append(x).append('\\n');",
                "    // macOS's java launcher takes -Xdock:name off the options and hands it on as APP_NAME_<pid>",
                "    s.append(\"dock=\").append(System.getenv(\"APP_NAME_\" + ProcessHandle.current().pid())).append('\\n');",
                "    for (String x : a) s.append(\"arg=\").append(x).append('\\n');",
                "    Path out = Path.of(System.getenv(\"MODDY_TEST_REC\"));",
                "    Path part = out.resolveSibling(out.getFileName() + \".part\");",
                "    Files.writeString(part, s.toString());",
                "    Files.move(part, out, StandardCopyOption.ATOMIC_MOVE);",
                "    System.exit(a.length == 0 ? 0 : 7);",
                "  }",
                "}", ""), StandardCharsets.UTF_8);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) throw new T.Skip("no compiler in this Java (a JRE): the recorder jar cannot be built");
        T.eq(0, javac.run(null, null, null, "--release", "21", "-d", classes.toString(), src.toString()), "javac Rec.java");
        Path jar = tmp.resolve("recorder.jar");
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "Rec");
        try (OutputStream o = Files.newOutputStream(jar); JarOutputStream j = new JarOutputStream(o, mf)) {
            j.putNextEntry(new JarEntry("Rec.class"));
            j.write(Files.readAllBytes(classes.resolve("Rec.class")));
            j.closeEntry();
        }
        return jar;
    }

    Path cachedJar() {
        return WIN ? home().resolve("AppData/Local/moddy-friends/installer/" + TAG + "/moddy-friends.jar")
                : home().resolve(".moddy-friends/installer/" + TAG + "/moddy-friends.jar");
    }

    /** -> {exit code, output, what the recorder wrote (null when it never ran)}. */
    Object[] paste(Path jar, String stampedSha, List<String> args, boolean waitForRecord) throws Exception {
        Path rec = tmp.resolve("rec.txt");
        Files.deleteIfExists(rec);
        ProcessBuilder pb = start(Script.PASTE_LINE, pasteLine(stampedSha), args);
        pb.environment().put("MODDY_FRIENDS_JAR", jar.toString());
        pb.environment().put("MODDY_TEST_REC", rec.toString());
        Object[] r = run(pb);
        for (int i = 0; waitForRecord && i < 120 && !Files.exists(rec); i++) Thread.sleep(500);   // javaw is detached
        return new Object[]{r[0], r[1], Files.exists(rec) ? Files.readString(rec, StandardCharsets.UTF_8) : null};
    }

    public void testThePasteLineOpensTheWindowOnTheMinecraftLaunchersJava() throws Exception {
        Path jar = recorderJar();
        Path mcj = runnableJavaHome(minecraftRuntime());
        Object[] r = paste(jar, sha256(Files.readAllBytes(jar)), List.of(), true);
        String rec = (String) r[2];
        T.check(rec != null, "the jar ran: " + r[1]);
        T.eq(0, r[0], (String) r[1]);
        T.contains((String) r[1], "Opening the Moddy Friends window");
        T.notContains(rec, "arg=");                                          // no command: the window
        String exe = rec.lines().filter(l -> l.startsWith("exe=")).findFirst().orElse("").substring(4);
        T.check(Path.of(exe).toAbsolutePath().normalize().startsWith(mcj.toAbsolutePath().normalize())
                || Path.of(exe).toRealPath().startsWith(Game.selfJava().getParent().getParent().toRealPath()),
                "it ran this Java from the Minecraft Launcher's folder: " + exe);
        if (WIN) T.check(exe.toLowerCase().endsWith("javaw.exe"), "javaw on Windows: " + exe);
        if (Files2.isMac()) {
            T.contains(rec, "dock=Moddy Friends\n");                        // -Xdock:name, as the launcher hands it on
            T.contains(rec, "jvm=-Dapple.awt.application.name=Moddy Friends");
        }
        T.eq(sha256(Files.readAllBytes(jar)), sha256(Files.readAllBytes(cachedJar())), "the jar kept in installer/<tag>/");
    }

    public void testThePasteLineRunsACommandWithTheJar() throws Exception {
        Path jar = recorderJar();
        runnableJavaHome(minecraftRuntime());
        Object[] r = paste(jar, sha256(Files.readAllBytes(jar)), List.of("friends", "list"), false);
        T.eq(7, r[0], (String) r[1]);                                         // the jar's own exit code
        T.contains((String) r[2], "arg=friends\narg=list\n");
        T.check(!Files.exists(cachedJar().resolveSibling("friends.py")), "the Python installer was not fetched");
    }

    public void testAJarThatIsNotThisReleasesNeverRuns() throws Exception {
        Path jar = recorderJar();
        runnableJavaHome(minecraftRuntime());
        Object[] r = paste(jar, "1".repeat(64), List.of(), false);
        T.eq(1, r[0], (String) r[1]);
        T.contains((String) r[1], "nothing was run");
        T.check(r[2] == null, "the jar did not run");
        T.check(!Files.exists(cachedJar()), "no jar kept");
    }
}
