package moddyfriends.mod;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import moddyfriends.mod.core.ConfigLines;

/**
 * AutoModpack's {@code automodpack/server.conf} on a host: this mod's own jar, Moddy's and every Moddy World's are left
 * out of the pack (its {@code exclude} lists), because every friend's game already has its own from the installer (F29:
 * Moddy and the Worlds at the versions the friend's own bundle pins), and a jar the pack carries that neither Modrinth
 * nor CurseForge knows makes AutoModpack show friends a red "not found" warning. Which mods those are:
 * {@link ConfigLines#moddyMods}, read off the mods loaded here ({@link #moddyMods()}).
 * And {@code automodpack/client.conf} on every player's game: the same ids in {@code pinned-mod-ids}, so a friend's
 * AutoModpack keeps loading them from the game's own mods folder (the pack never carries them, a first sync moves every
 * jar the pack does not carry out of that folder, and a pinned jar there wins over a copy an older pack synced).
 * AutoModpack reads client.conf before any mod is built, so this edit counts from the next start; the installer writes
 * it before the first.
 * No Minecraft classes: it runs before any mod is built ({@code EarlyLock}) as well as each hosting session.
 */
public final class AmpConfig {
    private AmpConfig() {}

    public enum Result { NO_FILE, ALREADY, ADDED, NO_LIST, FAILED }

    /**
     * Moddy and the Moddy Worlds loaded in this game ({@link ConfigLines#moddyMods}), from NeoForge's loading mod list
     * ({@code LoadingModList.get()}, there from mixin-config time on every version this mod is built for). When it
     * cannot be read: Moddy alone.
     */
    public static List<String> moddyMods() {
        try {
            java.util.Map<String, java.util.List<String>> deps = new java.util.LinkedHashMap<>();
            for (net.neoforged.fml.loading.moddiscovery.ModInfo m : net.neoforged.fml.loading.LoadingModList.get().getMods()) {
                java.util.List<String> on = new java.util.ArrayList<>();
                for (net.neoforged.neoforgespi.language.IModInfo.ModVersion v : m.getDependencies()) on.add(v.getModId());
                deps.put(m.getModId(), on);
            }
            return ConfigLines.moddyMods(deps);
        } catch (Throwable t) {
            return ConfigLines.moddyMods(java.util.Map.of());
        }
    }

    public static Result excludeShared(Path gameDir) {
        Path conf = gameDir.resolve("automodpack").resolve("server.conf");
        try {
            if (!Files.isRegularFile(conf)) return Result.NO_FILE;
            String text = Files.readString(conf, StandardCharsets.UTF_8);
            List<String> globs = ConfigLines.excludeGlobs(moddyMods());
            String fixed = ConfigLines.ampExclude(text, globs);
            if (fixed == null) {
                E4allBridge.LOG.warn("moddyfriends: AutoModpack's server.conf has no one-line exclude list; {} may reach friends' packs", globs);
                return Result.NO_LIST;
            }
            if (fixed.equals(text)) return Result.ALREADY;
            Path tmp = conf.resolveSibling("server.conf.moddyfriends.tmp");
            Files.writeString(tmp, fixed, StandardCharsets.UTF_8);
            Files.move(tmp, conf, StandardCopyOption.REPLACE_EXISTING);
            E4allBridge.LOG.info("moddyfriends: AutoModpack's server.conf now leaves {} out of the pack (friends have their own)", globs);
            return Result.ADDED;
        } catch (Exception e) {
            E4allBridge.LOG.warn("moddyfriends: could not edit AutoModpack's server.conf ({})", e.toString());
            return Result.FAILED;
        }
    }

    /** Adds this mod's, Moddy's and the Worlds' ids to AutoModpack's client.conf {@code pinned-mod-ids} (made when AutoModpack is in mods/). */
    public static Result pinShared(Path gameDir) {
        Path conf = gameDir.resolve("automodpack").resolve("client.conf");
        try {
            String text = null;
            if (Files.isRegularFile(conf)) text = Files.readString(conf, StandardCharsets.UTF_8);
            else if (!hasAutoModpack(gameDir.resolve("mods"))) return Result.NO_FILE;
            List<String> ids = ConfigLines.pinIds(moddyMods());
            String fixed = ConfigLines.ampPinAll(text, ids);
            if (fixed == null) {
                E4allBridge.LOG.warn("moddyfriends: AutoModpack's client.conf lists pinned-mod-ids over several lines; left as it is");
                return Result.NO_LIST;
            }
            if (fixed.equals(text)) return Result.ALREADY;
            Files.createDirectories(conf.getParent());
            Path tmp = conf.resolveSibling("client.conf.moddyfriends.tmp");
            Files.writeString(tmp, fixed, StandardCharsets.UTF_8);
            Files.move(tmp, conf, StandardCopyOption.REPLACE_EXISTING);
            E4allBridge.LOG.info("moddyfriends: AutoModpack's client.conf now keeps {} in this game's mods folder (pinned-mod-ids)", ids);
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
