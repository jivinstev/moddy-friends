package moddyfriends.mod.mixin;

import net.minecraft.client.server.IntegratedServer;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * No commands for guests: opening a world to friends (the Open to LAN screen, or /publish) never turns on "Allow
 * Commands" for everyone. The host keeps the commands their own world allows (vanilla gives the world's owner those
 * whatever this flag says).
 */
@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin {
    @ModifyVariable(method = "publishServer", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean moddyfriends$noCommandsForGuests(boolean allowCommandsForEveryone) {
        if (allowCommandsForEveryone) {
            LoggerFactory.getLogger("moddyfriends").info("moddyfriends: opened to friends with Allow Commands forced OFF for guests");
        }
        return false;
    }
}
