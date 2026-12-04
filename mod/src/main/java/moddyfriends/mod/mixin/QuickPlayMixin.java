package moddyfriends.mod.mixin;

import moddyfriends.mod.client.AmpInvite;
import net.minecraft.client.Minecraft;
import net.minecraft.client.quickplay.QuickPlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A join straight from the launcher ({@code --quickPlayMultiplayer ADDRESS}), as the invite link opens it. */
@Mixin(QuickPlay.class)
public abstract class QuickPlayMixin {
    @Inject(method = "joinMultiplayerWorld", at = @At("HEAD"))
    private static void moddyfriends$invite(Minecraft minecraft, String address, CallbackInfo ci) {
        AmpInvite.beforeConnect(address);
    }
}
