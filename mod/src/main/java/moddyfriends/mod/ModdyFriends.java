package moddyfriends.mod;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Moddy Friends: only real accounts on the host's friends list join (F15), Online Mode stays on (F14), guests get no
 * commands, e4all's Discord welcome is never shown, and AutoModpack follows each session's address. Everything here
 * is gameplay, so it is on {@code NeoForge.EVENT_BUS}; the client half is registered only on a client.
 */
@Mod("moddyfriends")
public final class ModdyFriends {
    public ModdyFriends(IEventBus modBus, Dist dist) {
        NeoForge.EVENT_BUS.addListener(ModdyFriends::onCommand);
        NeoForge.EVENT_BUS.addListener(ModdyFriends::onServerStarted);
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> Hosting.onServerTick(e.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> Hosting.stopped());
        if (dist == Dist.CLIENT) moddyfriends.mod.client.ClientEvents.register();
        E4allBridge.LOG.info("moddyfriends: friends list at {}", HostGuard.friendsFile());
    }

    private static void onServerStarted(ServerStartedEvent e) {
        if (!e.getServer().isDedicatedServer()) {
            E4allBridge.Online o = E4allBridge.keepOnlineModeOn();
            E4allBridge.LOG.info("moddyfriends: world opened; e4all Online Mode: {}", o);
        }
    }

    /** {@code /e4all offlinemode} (and its {@code /e4mc} alias, or inside {@code /execute}) is refused for everyone. */
    private static void onCommand(CommandEvent e) {
        ParseResults<CommandSourceStack> pr = e.getParseResults();
        if (!touchesOfflineMode(pr.getContext()) && !textSaysOfflineMode(pr.getReader().getString())) return;
        e.setCanceled(true);
        CommandSourceStack src = pr.getContext().getSource();
        src.sendFailure(Component.literal("Online Mode always stays on in this game, so only real Minecraft accounts can join."));
        E4allBridge.LOG.info("moddyfriends: refused '{}' from {}", pr.getReader().getString(), src.getTextName());
    }

    private static boolean touchesOfflineMode(CommandContextBuilder<CommandSourceStack> ctx) {
        for (CommandContextBuilder<CommandSourceStack> c = ctx; c != null; c = c.getChild()) {
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (n.getNode() instanceof LiteralCommandNode<?> l && l.getLiteral().equalsIgnoreCase("offlinemode")) return true;
            }
        }
        return false;
    }

    static boolean textSaysOfflineMode(String cmd) {
        String s = cmd.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.startsWith("/")) s = s.substring(1);
        return s.matches("(?s).*\\b(e4all|e4mc)\\s+offlinemode\\b.*");
    }
}
