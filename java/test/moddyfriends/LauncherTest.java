package moddyfriends;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The launch scripts (launchers/) find a Java the computer already has, in the issue's order, and skip one too old:
 * run against made-up launcher folders in a temporary home, on this system's script (moddy-friends.sh, or on Windows
 * "Moddy Friends.cmd"), asking only which Java they would use (MODDY_FRIENDS_WHICH_JAVA=1).
 */
public class LauncherTest extends T.Fixture {
    static final boolean WIN = Files2.isWindows();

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

    Path minecraftRuntime() {
        Path h = home();
        if (WIN) return h.resolve("AppData/Roaming/.minecraft/runtime/java-runtime-delta/windows-x64/java-runtime-delta");
        if (Files2.isMac()) return h.resolve("Library/Application Support/minecraft/runtime/java-runtime-delta/mac-os/java-runtime-delta");
        return h.resolve(".minecraft/runtime/java-runtime-delta/linux/java-runtime-delta");
    }

    Path prismJava() {
        Path h = home();
        if (WIN) return h.resolve("AppData/Roaming/PrismLauncher/java/jdk-17");
        if (Files2.isMac()) return h.resolve("Library/Application Support/PrismLauncher/java/jdk-17");
        return h.resolve(".local/share/PrismLauncher/java/jdk-17");
    }

    /** -> what the script says it would use. */
    String which(Path javaHomeEnv) throws Exception {
        Path launchers = T.root().resolve("launchers");
        List<String> cmd = new ArrayList<>();
        if (WIN) cmd.addAll(List.of("cmd.exe", "/c", "call", launchers.resolve("Moddy Friends.cmd").toString()));
        else cmd.addAll(List.of("sh", launchers.resolve("moddy-friends.sh").toString()));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("MODDY_FRIENDS_WHICH_JAVA", "1");
        env.put("HOME", home().toString());
        env.put("USERPROFILE", home().toString());
        env.put("APPDATA", home().resolve("AppData/Roaming").toString());
        env.put("LOCALAPPDATA", home().resolve("AppData/Local").toString());
        env.remove("XDG_DATA_HOME");
        if (javaHomeEnv != null) env.put("JAVA_HOME", javaHomeEnv.toString());
        else env.remove("JAVA_HOME");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        T.check(p.waitFor(120, TimeUnit.SECONDS), "the script finished");
        T.eq(0, p.exitValue(), out);
        return out;
    }

    public void testTheMinecraftLaunchersJavaComesFirstAndAnOldOneIsSkipped() throws Exception {
        javaHome(prismJava(), "17.0.2");
        Path mcj = javaHome(minecraftRuntime(), "21.0.7");
        Path other = javaHome(tmp.resolve("jdk-25"), "25.0.1");
        String out = which(other);
        T.contains(out, "the Minecraft Launcher");
        T.contains(out.replace('\\', '/'), "java-runtime-delta");
        T.rmtree(mcj);
        out = which(other);
        T.contains(out, "JAVA_HOME");                            // Prism's Java 17 is too old, so JAVA_HOME
        T.notContains(out, "jdk-17");
    }

    public void testANewEnoughPrismJavaIsUsedBeforeJavaHome() throws Exception {
        javaHome(home().resolve(WIN ? "AppData/Roaming/PrismLauncher/java/jdk-21" : Files2.isMac()
                ? "Library/Application Support/PrismLauncher/java/jdk-21" : ".local/share/PrismLauncher/java/jdk-21"), "21.0.5");
        String out = which(javaHome(tmp.resolve("jdk-25"), "25.0.1"));
        T.contains(out, "Prism Launcher");
    }
}
