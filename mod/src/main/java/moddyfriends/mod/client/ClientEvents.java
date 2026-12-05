package moddyfriends.mod.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.time.Instant;
import moddyfriends.mod.E4allBridge;
import moddyfriends.mod.HostGuard;
import moddyfriends.mod.Hosting;
import moddyfriends.mod.core.FriendsFile;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ShareToLanScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * The client half: e4all's Online Mode buttons hidden on every screen, "Allow Commands" shown off and locked on Open
 * to LAN, the Play with Friends (and Copy invite) buttons on the pause and title screens, and the host's "[Add as friend]".
 * Loaded only on a client ({@code Dist.CLIENT}).
 */
public final class ClientEvents {
    private ClientEvents() {}

    /** The button and the screen it opens (#36): not "Friends", which from 26.2 is Minecraft's own list's button. */
    static final String LABEL = "Play with Friends";
    /** Wide enough for LABEL; the e2e harness clicks the button's centre by place (FRIENDS_BUTTON_GUI). */
    static final int BUTTON_WIDTH = 110;

    static final Component NO_COMMANDS_TIP = Component.literal(
            "Friends can't use commands in your world: it keeps your world safe. You keep your own.");

    public static void register() {
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Init.Post e) -> onInit(e));
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Render.Pre e) -> hideOnlineMode(e.getScreen()));
        NeoForge.EVENT_BUS.addListener(ClientEvents::onClientCommands);
        NeoForge.EVENT_BUS.addListener(FriendsPlaying::onInit);
        NeoForge.EVENT_BUS.addListener(FriendsPlaying::onRender);
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> LobbyClient.onClientTick(Minecraft.getInstance()));
        LobbyClient.init();
    }

    private static void onInit(ScreenEvent.Init.Post e) {
        Screen s = e.getScreen();
        hideOnlineMode(s);
        Minecraft mc = Minecraft.getInstance();
        if (s instanceof ShareToLanScreen) lockAllowCommands(s);
        if (s instanceof PauseScreen p && p.showsPauseMenu()) {
            e.addListener(Button.builder(Component.literal(LABEL), b -> mc.setScreen(new FriendsScreen(s)))
                    .bounds(6, 6, BUTTON_WIDTH, 20).build());
            String invite = Hosting.currentInvite();
            if (invite != null) {
                e.addListener(Button.builder(Component.literal("Copy invite"), b -> copyInvite(mc, b))
                        .bounds(6 + BUTTON_WIDTH + 4, 6, 90, 20).tooltip(Tooltip.create(Component.literal("Copy the address your friends join with")))
                        .build());
            }
        }
        if (s instanceof TitleScreen) {
            e.addListener(Button.builder(Component.literal(LABEL), b -> mc.setScreen(new FriendsScreen(s)))
                    .bounds(6, 6, BUTTON_WIDTH, 20).build());
        }
    }

    static void copyInvite(Minecraft mc, Button b) {
        String invite = Hosting.currentInvite();
        if (invite == null) return;
        mc.keyboardHandler.setClipboard(invite);
        b.setMessage(Component.literal("Copied!"));
        E4allBridge.LOG.info("moddyfriends: invite copied to the clipboard");
    }

    /** e4all's "Online Mode" buttons (Open to LAN and the options screens): hidden and inert, never removed. */
    static void hideOnlineMode(Screen s) {
        for (GuiEventListener l : s.children()) {
            if (l instanceof AbstractWidget w && w.visible && mentions(w.getMessage(), "text.e4all_minecraft.onlineMode")) {
                w.visible = false;
                w.active = false;
                E4allBridge.LOG.info("moddyfriends: hid e4all's Online Mode button on {}", s.getClass().getSimpleName());
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void lockAllowCommands(Screen s) {
        for (GuiEventListener l : s.children()) {
            if (l instanceof CycleButton c && mentions(c.getMessage(), "selectWorld.allowCommands")) {
                try {
                    c.setValue(Boolean.FALSE);
                } catch (RuntimeException ignored) {
                    // a value it does not know: it stays as it is, and the server forces it off anyway
                }
                c.active = false;
                c.setTooltip(Tooltip.create(NO_COMMANDS_TIP));
                E4allBridge.LOG.info("moddyfriends: Allow Commands shown OFF and locked on Open to LAN");
            }
        }
    }

    static boolean mentions(Component c, String keyPrefix) {
        if (c == null) return false;
        if (c.getContents() instanceof TranslatableContents t) {
            if (t.getKey().startsWith(keyPrefix)) return true;
            for (Object a : t.getArgs()) if (a instanceof Component ac && mentions(ac, keyPrefix)) return true;
        }
        for (Component sib : c.getSiblings()) if (mentions(sib, keyPrefix)) return true;
        return false;
    }

    /** {@code /moddyfriends add <uuid>}: what the host's "[Add as friend]" runs, on the host's own game only. */
    private static void onClientCommands(RegisterClientCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("moddyfriends").then(Commands.literal("add")
                .then(Commands.argument("uuid", StringArgumentType.word()).executes(ctx -> {
                    String hex = StringArgumentType.getString(ctx, "uuid");
                    String name = HostGuard.pendingName(hex);
                    if (name == null) {
                        ctx.getSource().sendSystemMessage(Component.literal("That player hasn't tried to join your game lately. Add friends by name from Play with Friends in the pause menu.").withStyle(ChatFormatting.GRAY));
                        return 0;
                    }
                    try {
                        FriendsFile.add(HostGuard.friendsFile(), hex, name, Instant.now());
                        HostGuard.forget(hex);
                        E4allBridge.LOG.info("moddyfriends: host added a friend from chat");
                        ctx.getSource().sendSystemMessage(Component.literal(name + " is now your friend. They can join now.").withStyle(ChatFormatting.GREEN));
                        return 1;
                    } catch (IOException x) {
                        ctx.getSource().sendSystemMessage(Component.literal("Couldn't add " + name + ": " + x.getMessage()).withStyle(ChatFormatting.RED));
                        return 0;
                    }
                }))));
    }
}
