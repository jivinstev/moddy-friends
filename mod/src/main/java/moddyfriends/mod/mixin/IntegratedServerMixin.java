package moddyfriends.mod.mixin;

import net.minecraft.client.server.IntegratedServer;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * No commands for guests: opening a world to friends (the Open to LAN screen, or /publish) never turns on "Allow
 * Commands" for everyone. The host keeps the commands their own world allows (vanilla gives the world's owner those
 * whatever this flag says).
 */
@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin {
    @ModifyVariable(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;Lnet/minecraft/world/level/GameType;ZI)Z", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean moddyfriends$noCommandsForGuests(boolean allowCommandsForEveryone) {
        if (allowCommandsForEveryone) {
            LoggerFactory.getLogger("moddyfriends").info("moddyfriends: opened to friends with Allow Commands forced OFF for guests");
        }
        return false;
    }

    // 26.2: publishServer has a second overload, (scope, port), with no boolean, so the one above names its descriptor.
    // The Open to LAN screen is the Multiplayer Options screen, which publishes with publishServer(scope, port) and
    // sets the guests' commands on their own (setCommandsAllowedForOtherPlayers); with none set they follow the world's
    // own Allow Commands. Every one of those paths reads this method, so guests never get commands, as on 1.21.
    @Inject(method = "commandsAllowedForOtherPlayers", at = @At("HEAD"), cancellable = true)
    private void moddyfriends$noCommandsForGuestsEver(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }
}
