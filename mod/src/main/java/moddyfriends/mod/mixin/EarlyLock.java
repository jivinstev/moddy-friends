package moddyfriends.mod.mixin;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import moddyfriends.mod.E4allBridge;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Not a mixin: the earliest point this mod runs (mixin configs are read before any mod is built), used to fix e4all's
 * config file before e4all reads it (Online Mode on, F14; the Discord welcome off; Dialtone and its voice on), and
 * AutoModpack's server.conf before AutoModpack builds its pack (this mod's, Moddy's and the Moddy Worlds' jars left
 * out) and its client.conf (those kept in the game's own mods folder). It changes no class.
 */
public final class EarlyLock implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
        Path config;
        boolean e4all = false;
        try {
            config = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get();
        } catch (Throwable t) {
            config = Path.of("config");
        }
        try {
            e4all = net.neoforged.fml.loading.FMLLoader.getLoadingModList().getModFileById("e4all") != null;
        } catch (Throwable t) {
            // unknown: only an existing file is edited
        }
        E4allBridge.lockOnDisk(config, e4all);
        Path game;
        try {
            game = net.neoforged.fml.loading.FMLPaths.GAMEDIR.get();
        } catch (Throwable t) {
            game = Path.of(".");
        }
        moddyfriends.mod.AmpConfig.excludeShared(game);   // before AutoModpack builds the pack at start
        moddyfriends.mod.AmpConfig.pinShared(game);       // a friend's AutoModpack keeps its own Moddy Friends, Moddy, Worlds
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
