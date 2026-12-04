package moddyfriends.mod;

import com.mojang.authlib.GameProfile;
import io.netty.channel.local.LocalAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import moddyfriends.mod.core.FriendsFile;
import moddyfriends.mod.core.JoinRule;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * The join rule on the host's own game (an integrated server; a dedicated server is left alone). Called by
 * {@code PlayerListMixin} for every login; returns the refusal to show, or null to leave vanilla's answer.
 */
public final class HostGuard {
    private HostGuard() {}

    /** Real accounts refused because they are not friends yet, so the host's "[Add as friend]" can add them. */
    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();
    private static final long PENDING_MS = 60 * 60 * 1000L;

    record Pending(String name, long at) {}

    /** The friends file this game reads (overridable for tests with -Dmoddyfriends.friendsFile). */
    public static Path friendsFile() {
        String p = System.getProperty("moddyfriends.friendsFile");
        return p != null && !p.isEmpty() ? Path.of(p) : FriendsFile.defaultPath();
    }

    /** The name of a real account this game refused (as not a friend) in the last hour, or null. */
    public static String pendingName(String uuidHex) {
        Pending p = PENDING.get(uuidHex);
        return p != null && System.currentTimeMillis() - p.at() < PENDING_MS ? p.name() : null;
    }

    public static void forget(String uuidHex) {
        PENDING.remove(uuidHex);
    }

    public static Component check(MinecraftServer server, SocketAddress address, GameProfile profile) {
        if (server == null || server.isDedicatedServer()) return null;
        if (address == null || address instanceof LocalAddress || server.isSingleplayerOwner(profile)) return null;

        E4allBridge.Online online = E4allBridge.keepOnlineModeOn();
        if (online == E4allBridge.Online.STUCK_OFF) {
            tellHost(server, Component.literal("Online Mode could not be switched back on. Only real accounts can join anyway, but please restart the game.").withStyle(ChatFormatting.RED));
        }
        String waiting = Hosting.notReadyReason();
        if (waiting != null) {
            E4allBridge.LOG.info("moddyfriends: held back {} ({}): {}", profile.getName(), profile.getId(), waiting);
            return Component.literal(waiting);
        }

        UUID id = profile.getId();
        FriendsFile.Snapshot list = FriendsFile.read(friendsFile());
        JoinRule.Verdict v = JoinRule.decide(false, id, list);
        GameProfile host = server.getSingleplayerProfile();
        String hostName = host == null ? null : host.getName();
        String name = profile.getName();
        E4allBridge.LOG.info("moddyfriends: join by {} ({}, uuid version {}): {}", name, id, id == null ? "-" : id.version(), v);
        switch (v) {
            case ADMIT:
                return null;
            case NOT_REAL_ACCOUNT:
                tellHost(server, Component.literal("Someone called \"" + name + "\" tried to join without a real Minecraft account, and was kept out.").withStyle(ChatFormatting.GRAY));
                break;
            case LIST_UNREADABLE:
                tellHost(server, Component.literal(name + " tried to join, but your friends list can't be read (" + list.problem()
                        + "), so nobody else can join. Open Friends from the pause menu to see it.").withStyle(ChatFormatting.RED));
                break;
            case NOT_A_FRIEND: {
                String hex = FriendsFile.hex(id);
                PENDING.put(hex, new Pending(name, System.currentTimeMillis()));
                MutableComponent add = Component.literal("[Add as friend]").setStyle(Style.EMPTY.withColor(ChatFormatting.GREEN)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent.RunCommand("/moddyfriends add " + hex))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("Add " + name + " to your friends list"))));
                tellHost(server, Component.literal(name + " wants to join, but isn't on your friends list. ").append(add));
                break;
            }
            default:
                break;
        }
        return Component.literal(JoinRule.message(v, hostName, name));
    }

    /** A chat line for the host (the world's owner), on the server thread. */
    public static void tellHost(MinecraftServer server, Component msg) {
        server.execute(() -> {
            GameProfile host = server.getSingleplayerProfile();
            ServerPlayer p = host == null ? null : server.getPlayerList().getPlayer(host.getId());
            if (p != null) p.sendSystemMessage(msg);
            else E4allBridge.LOG.info("moddyfriends: (host not in the world) {}", msg.getString());
        });
    }
}
