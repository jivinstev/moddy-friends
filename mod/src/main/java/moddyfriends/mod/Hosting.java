package moddyfriends.mod;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import moddyfriends.mod.core.ConfigLines;
import moddyfriends.mod.core.Invite;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;

/**
 * Each hosting session's address: when e4all is given a domain (a new session, or a reassigned domain), point
 * AutoModpack's modpack host at it (its own server.conf, then its own {@code /automodpack config reload} and
 * {@code /automodpack host restart}), read AutoModpack's certificate fingerprint ({@code /automodpack host
 * fingerprint}), and give the host the invite friends copy: {@code domain#amp1=<fingerprint>}. Guests are held back
 * ("getting ready") until that is done, so none arrives at a modpack host still pointing at the last session. If any
 * step fails the host is told in plain words; the game is never left silently half set up.
 */
public final class Hosting {
    private Hosting() {}

    private static volatile String domain;          // the e4all domain being (or last) handled
    private static volatile String invite;          // what friends copy, once ready
    private static volatile Session session;        // the same, as the lobby advertises it
    private static volatile String settingUp;       // non-null while AutoModpack is being pointed at `domain`
    private static volatile long settingUpSince;
    private static int tick;
    private static final long HOLD_MS = 45_000;

    /** A session ready for friends: e4all's address and AutoModpack's certificate fingerprint (null when none). */
    public record Session(String host, int port, String fingerprint) {}

    /** The session being hosted now, once AutoModpack points at it, or null. Read by the lobby's advertiser. */
    public static Session currentSession() {
        return session;
    }

    /** The world closed: nothing is hosted any more (the lobby withdraws on its next look). */
    public static void stopped() {
        domain = null;
        invite = null;
        session = null;
        settingUp = null;
    }

    /** The invite for the session being hosted now, or null. Read by the pause and Friends screens. */
    public static String currentInvite() {
        return invite;
    }

    /** Why a guest must wait a moment, or null. */
    static String notReadyReason() {
        String s = settingUp;
        if (s == null || System.currentTimeMillis() - settingUpSince > HOLD_MS) return null;
        return "This game is still getting ready for friends. Try again in a few seconds.";
    }

    public static void onServerTick(MinecraftServer server) {
        if (server.isDedicatedServer() || ++tick % 20 != 0) return;
        String d = E4allBridge.assignedDomain();
        if (d == null) {
            if (domain != null) E4allBridge.LOG.info("moddyfriends: hosting stopped");
            domain = null;
            invite = null;
            session = null;
            return;
        }
        if (d.equals(domain)) return;
        domain = d;
        invite = null;
        session = null;
        E4allBridge.keepOnlineModeOn();
        Invite.Endpoint ep = Invite.endpoint(d);
        if (ep == null) {
            E4allBridge.LOG.warn("moddyfriends: e4all's domain is not a host name; no invite");
            return;
        }
        E4allBridge.LOG.info("moddyfriends: e4all gave this game an address");
        // AutoModpack's jar on NeoForge is a loader whose mod is "automodpack_mod" (the outer id never reaches ModList)
        if (!ModList.get().isLoaded("automodpack_mod") && !ModList.get().isLoaded("automodpack")) {
            ready(server, ep, null, null);
            return;
        }
        settingUp = d;
        settingUpSince = System.currentTimeMillis();
        Thread t = new Thread(() -> pointAutoModpack(server, d, ep), "moddyfriends-automodpack");
        t.setDaemon(true);
        t.start();
    }

    private static void pointAutoModpack(MinecraftServer server, String forDomain, Invite.Endpoint ep) {
        String problem = null;
        String fingerprint = null;
        try {
            Path conf = FMLPaths.GAMEDIR.get().resolve("automodpack").resolve("server.conf");
            if (!Files.isRegularFile(conf)) {
                problem = "AutoModpack's settings file is missing";
            } else {
                boolean excluded = AmpConfig.excludeOwnJar(FMLPaths.GAMEDIR.get()) == AmpConfig.Result.ADDED;
                String text = Files.readString(conf, StandardCharsets.UTF_8);
                String fixed = ConfigLines.ampEndpoint(text, ep.host(), ep.port());
                if (!fixed.equals(text)) {
                    Path tmp = conf.resolveSibling("server.conf.moddyfriends.tmp");
                    Files.writeString(tmp, fixed, StandardCharsets.UTF_8);
                    Files.move(tmp, conf, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                E4allBridge.LOG.info("moddyfriends: AutoModpack advertised-endpoint set");
                List<String> out = run(server, "automodpack config reload",
                        s -> s.contains("config reloaded") || s.contains("Error") || s.contains("failed"), 20_000);
                if (out.stream().noneMatch(s -> s.contains("config reloaded"))) {
                    problem = "AutoModpack did not take the new address (" + last(out) + ")";
                } else {
                    if (excluded) {      // the pack was built with this mod's jar in it: build it again without
                        out = run(server, "automodpack generate", s -> s.contains("PUBLISHED") || s.contains("NO_CHANGES") || s.contains("FAILED"), 60_000);
                        if (out.stream().noneMatch(s -> s.contains("PUBLISHED") || s.contains("NO_CHANGES"))) {
                            E4allBridge.LOG.warn("moddyfriends: AutoModpack did not rebuild the pack ({})", last(out));
                        }
                    }
                    out = run(server, "automodpack host restart",
                            s -> s.contains("hosting restarted") || s.contains("Couldn't") || s.contains("failed") || s.contains("disabled"), 30_000);
                    if (out.stream().noneMatch(s -> s.contains("hosting restarted"))) {
                        problem = "AutoModpack's modpack host did not restart (" + last(out) + ")";
                    } else {
                        for (int k = 0; k < 5 && fingerprint == null; k++) {
                            out = run(server, "automodpack host fingerprint", s -> s.contains("ingerprint"), 10_000);
                            for (String s : out) if (fingerprint == null) fingerprint = Invite.findFingerprint(s);
                            if (fingerprint == null) Thread.sleep(1000);
                        }
                        if (fingerprint == null) problem = "AutoModpack gave no certificate fingerprint (" + last(out) + ")";
                    }
                }
            }
        } catch (Exception e) {
            problem = "AutoModpack could not be set up (" + e.getClass().getSimpleName() + ")";
            E4allBridge.LOG.warn("moddyfriends: AutoModpack setup failed", e);
        }
        final String why = problem, fp = fingerprint;
        server.execute(() -> {
            if (!forDomain.equals(domain)) return;          // a newer domain took over; its own run reports
            settingUp = null;
            ready(server, ep, fp, why);
        });
    }

    private static String last(List<String> out) {
        return out.isEmpty() ? "no answer" : out.get(out.size() - 1);
    }

    /** Runs one of AutoModpack's own commands as the server (permission 4) and collects what it says. */
    private static List<String> run(MinecraftServer server, String command, Predicate<String> done, long timeoutMs)
            throws InterruptedException {
        List<String> said = new CopyOnWriteArrayList<>();
        CommandSource sink = new CommandSource() {
            @Override
            public void sendSystemMessage(Component c) {
                said.add(c.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        server.execute(() -> {
            CommandSourceStack src = server.createCommandSourceStack().withSource(sink).withPermission(net.minecraft.server.permissions.LevelBasedPermissionSet.OWNER);
            server.getCommands().performPrefixedCommand(src, command);
        });
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (said.stream().anyMatch(done)) break;
            Thread.sleep(200);
        }
        E4allBridge.LOG.info("moddyfriends: /{} -> {} line(s)", command.split(" ", 2)[0], said.size());
        return said;
    }

    private static void ready(MinecraftServer server, Invite.Endpoint ep, String fingerprint, String problem) {
        invite = Invite.text(ep, fingerprint);
        session = new Session(ep.host(), ep.port(), Invite.fingerprint(fingerprint));
        E4allBridge.LOG.info("moddyfriends: invite ready{}", problem == null ? "" : " (AutoModpack: " + problem + ")");
        if (problem != null) {
            HostGuard.tellHost(server, Component.literal("Friends who don't have your mods yet may not get them this time: "
                    + problem + ". Close the world and open it to friends again to retry.").withStyle(ChatFormatting.RED));
        }
        Component copy = Component.literal("[Copy invite]").setStyle(Style.EMPTY.withColor(ChatFormatting.GREEN).withUnderlined(true)
                .withClickEvent(new ClickEvent.CopyToClipboard(invite))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(invite))));
        HostGuard.tellHost(server, Component.literal("Your friends can join with this invite. ").append(copy));
    }
}
