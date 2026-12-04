package moddyfriends.mod;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import moddyfriends.mod.core.ConfigLines;

/**
 * AutoModpack's {@code automodpack/server.conf} on a host: this mod's own jar is left out of the pack (its
 * {@code exclude} lists), because every friend's game already has the identical jar from the installer, and a jar the
 * pack carries that neither Modrinth nor CurseForge knows makes AutoModpack show friends a red "not found" warning.
 * No Minecraft classes: it runs before any mod is built ({@code EarlyLock}) as well as each hosting session.
 */
public final class AmpConfig {
    private AmpConfig() {}

    public enum Result { NO_FILE, ALREADY, ADDED, NO_LIST, FAILED }

    public static Result excludeOwnJar(Path gameDir) {
        Path conf = gameDir.resolve("automodpack").resolve("server.conf");
        try {
            if (!Files.isRegularFile(conf)) return Result.NO_FILE;
            String text = Files.readString(conf, StandardCharsets.UTF_8);
            String fixed = ConfigLines.ampExclude(text, List.of(ConfigLines.OWN_JAR_GLOB));
            if (fixed == null) {
                E4allBridge.LOG.warn("moddyfriends: AutoModpack's server.conf has no one-line exclude list; {} may reach friends' packs", ConfigLines.OWN_JAR_GLOB);
                return Result.NO_LIST;
            }
            if (fixed.equals(text)) return Result.ALREADY;
            Path tmp = conf.resolveSibling("server.conf.moddyfriends.tmp");
            Files.writeString(tmp, fixed, StandardCharsets.UTF_8);
            Files.move(tmp, conf, StandardCopyOption.REPLACE_EXISTING);
            E4allBridge.LOG.info("moddyfriends: AutoModpack's server.conf now leaves {} out of the pack (friends have it already)", ConfigLines.OWN_JAR_GLOB);
            return Result.ADDED;
        } catch (Exception e) {
            E4allBridge.LOG.warn("moddyfriends: could not edit AutoModpack's server.conf ({})", e.toString());
            return Result.FAILED;
        }
    }
}
