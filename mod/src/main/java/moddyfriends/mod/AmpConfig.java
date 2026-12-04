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
 * And {@code automodpack/client.conf} on every player's game: this mod's id in {@code pinned-mod-ids}, so a friend's
 * AutoModpack keeps loading this mod from the game's own mods folder (the pack never carries it, and a first sync moves
 * every jar the pack does not carry out of that folder). AutoModpack reads client.conf before any mod is built, so this
 * edit counts from the next start; the installers write it before the first.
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

    /** Adds this mod's id to AutoModpack's client.conf {@code pinned-mod-ids} (made when AutoModpack is in mods/). */
    public static Result pinOwnMod(Path gameDir) {
        Path conf = gameDir.resolve("automodpack").resolve("client.conf");
        try {
            String text = null;
            if (Files.isRegularFile(conf)) text = Files.readString(conf, StandardCharsets.UTF_8);
            else if (!hasAutoModpack(gameDir.resolve("mods"))) return Result.NO_FILE;
            String fixed = ConfigLines.ampPin(text, ConfigLines.OWN_MOD_ID);
            if (fixed == null) {
                E4allBridge.LOG.warn("moddyfriends: AutoModpack's client.conf lists pinned-mod-ids over several lines; left as it is");
                return Result.NO_LIST;
            }
            if (fixed.equals(text)) return Result.ALREADY;
            Files.createDirectories(conf.getParent());
            Path tmp = conf.resolveSibling("client.conf.moddyfriends.tmp");
            Files.writeString(tmp, fixed, StandardCharsets.UTF_8);
            Files.move(tmp, conf, StandardCopyOption.REPLACE_EXISTING);
            E4allBridge.LOG.info("moddyfriends: AutoModpack's client.conf now keeps {} in this game's mods folder (pinned-mod-ids)", ConfigLines.OWN_MOD_ID);
            return Result.ADDED;
        } catch (Exception e) {
            E4allBridge.LOG.warn("moddyfriends: could not edit AutoModpack's client.conf ({})", e.toString());
            return Result.FAILED;
        }
    }

    private static boolean hasAutoModpack(Path mods) {
        try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(mods, "automodpack*.jar")) {
            return ds.iterator().hasNext();
        } catch (Exception e) {
            return false;
        }
    }
}
