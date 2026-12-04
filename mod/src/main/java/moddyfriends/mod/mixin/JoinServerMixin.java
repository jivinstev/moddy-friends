package moddyfriends.mod.mixin;

import moddyfriends.mod.client.AmpInvite;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A join from the server list or Direct Connection, with the address as the player pasted it (an invite's
 * {@code #amp1=} pin still on it: AutoModpack strips it later, inside the connect). {@link AmpInvite} runs first.
 */
@Mixin(JoinMultiplayerScreen.class)
public abstract class JoinServerMixin {
    @Inject(method = "join", at = @At("HEAD"))
    private void moddyfriends$invite(ServerData server, CallbackInfo ci) {
        if (server != null) AmpInvite.beforeConnect(server.ip);
    }
}
