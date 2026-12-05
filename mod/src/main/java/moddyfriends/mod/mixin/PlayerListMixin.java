package moddyfriends.mod.mixin;

import com.mojang.authlib.GameProfile;
import java.net.SocketAddress;
import moddyfriends.mod.HostGuard;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The join rule at the vanilla whitelist point: after vanilla (and any other mod) has answered, the host's friends
 * list has the last word for a guest. The decision itself is {@code core.JoinRule}; this only carries it out.
 */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Inject(method = "canPlayerLogin", at = @At("RETURN"), cancellable = true)
    private void moddyfriends$friendsOnly(SocketAddress address, net.minecraft.server.players.NameAndId profile, CallbackInfoReturnable<Component> cir) {
        Component ours = HostGuard.check(((PlayerList) (Object) this).getServer(), address, profile);
        if (ours != null) cir.setReturnValue(ours);
    }
}
