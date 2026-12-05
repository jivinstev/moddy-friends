package moddyfriends.mod.client;

import java.util.ArrayList;
import java.util.List;
import moddyfriends.mod.E4allBridge;
import moddyfriends.mod.HostGuard;
import moddyfriends.mod.core.FriendsFile;
import moddyfriends.mod.core.Lobby;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * "Friends playing" at the top of the Multiplayer screen: each mutual friend's game (rule M, {@link Lobby#visible})
 * with their face, name, Minecraft version and Join; a game on another version is shown greyed, "Playing on 1.21.4".
 * The server list moves down to make room. Join approves the host's new address in AutoModpack exactly as the
 * invite does ({@link AmpInvite}), then connects through e4all's address like any server.
 */
final class FriendsPlaying {
    private FriendsPlaying() {}

    static final int ROWS = 2, ROW = 24, HEAD = 14, TOP = 32;
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFFA0A0A0, DIM = 0xFF707070, GOLD = 0xFFFFD86E;

    private static Screen screen;
    private static ServerSelectionList list;
    private static final List<Button> JOIN = new ArrayList<>();
    private static Button more;
    private static int page;
    private static int band = -1;

    /** What is shown now: the lobby's last answer under rule M, against this computer's friends list. */
    static List<Lobby.Shown> shown() {
        LobbyClient.Found f = LobbyClient.found();
        if (f.state() != LobbyClient.State.OK) return List.of();
        return Lobby.visible(f.games(), FriendsFile.read(HostGuard.friendsFile()), LobbyClient.mcVersion());
    }

    static String status(List<Lobby.Shown> s) {
        LobbyClient.Found f = LobbyClient.found();
        return switch (f.state()) {
            case IDLE, LOOKING -> "Looking for friends' games...";
            case UNREACHABLE -> "Can't reach the lobby right now.";
            case OFF -> "Sign in to Minecraft to see your friends' games.";
            case OK -> s.isEmpty() ? "None of your friends is hosting a game you can join right now." : null;
        };
    }

    static void onInit(ScreenEvent.Init.Post e) {
        if (!(e.getScreen() instanceof JoinMultiplayerScreen s)) return;
        screen = s;
        list = null;
        for (GuiEventListener l : e.getListenersList()) if (l instanceof ServerSelectionList sl) list = sl;
        JOIN.clear();
        for (int k = 0; k < ROWS; k++) {
            final int row = k;
            Button b = Button.builder(Component.literal("Join"), x -> join(row)).bounds(0, 0, 50, 20).build();
            b.visible = false;
            JOIN.add(b);
            e.addListener(b);
        }
        more = Button.builder(Component.literal("More"), x -> page++).bounds(0, 0, 40, 14).build();
        more.visible = false;
        e.addListener(more);
        band = -1;
        layout(s);
    }

    private static int left(Screen s) {
        return s.width / 2 - 152;
    }

    /** Places the rows and moves the server list down by the section's height (only when it changes). */
    static void layout(Screen s) {
        if (s != screen) return;
        List<Lobby.Shown> shown = shown();
        int pages = Math.max(1, (shown.size() + ROWS - 1) / ROWS);
        if (page >= pages) page = 0;
        int rows = Math.min(ROWS, shown.size() - page * ROWS);
        int h = HEAD + Math.max(rows, 0) * ROW + (rows == 0 ? 12 : 2);
        if (h != band && list != null) {
            band = h;
            list.setRectangle(s.width, s.height - 64 - TOP - h, 0, TOP + h);
        }
        for (int k = 0; k < ROWS; k++) {
            Button b = JOIN.get(k);
            int i = page * ROWS + k;
            b.visible = i < shown.size();
            if (!b.visible) continue;
            Lobby.Shown sh = shown.get(i);
            b.active = sh.joinable();
            b.setTooltip(sh.joinable() ? null : Tooltip.create(Component.literal(
                    sh.game().name() + " is playing Minecraft " + sh.game().mc() + ". Start that version to join.")));
            b.setX(left(s) + 304 - 50);
            b.setY(TOP + HEAD + k * ROW + 2);
        }
        more.visible = shown.size() > ROWS;
        more.setX(left(s) + 304 - 40);
        more.setY(TOP);
    }

    static void onRender(ScreenEvent.Render.Post e) {
        if (e.getScreen() != screen) return;
        layout(screen);
        GuiGraphicsExtractor g = e.getGuiGraphics();
        Minecraft mc = Minecraft.getInstance();
        int x = left(screen);
        List<Lobby.Shown> shown = shown();
        g.text(mc.font, Component.literal("Friends playing"), x, TOP + 3, GOLD);
        String st = status(shown);
        if (st != null) {
            g.text(mc.font, Component.literal(st), x, TOP + HEAD + 1, GREY);
            return;
        }
        for (int k = 0; k < ROWS; k++) {
            int i = page * ROWS + k;
            if (i >= shown.size()) break;
            Lobby.Shown sh = shown.get(i);
            int y = TOP + HEAD + k * ROW;
            PlayerFaceExtractor.extractRenderState(g, Profiles.skin(sh.game().host()), x, y + 2, 20);
            g.text(mc.font, sh.game().name(), x + 26, y + 2, sh.joinable() ? WHITE : DIM);
            g.text(mc.font, Lobby.versionLine(sh), x + 26, y + 13, sh.joinable() ? GREY : DIM);
        }
    }

    private static void join(int row) {
        List<Lobby.Shown> shown = shown();
        int i = page * ROWS + row;
        if (screen == null || i >= shown.size() || !shown.get(i).joinable()) return;
        connect(screen, shown.get(i).game());
    }

    /** Join a friend's advertised game: the invite's AutoModpack approval first, then an ordinary connect. */
    static void connect(Screen from, Lobby.Game game) {
        Minecraft mc = Minecraft.getInstance();
        boolean amp = ModList.get().isLoaded("automodpack_mod") || ModList.get().isLoaded("automodpack");
        String address = Lobby.joinAddress(game, amp);
        AmpInvite.beforeConnect(address);
        E4allBridge.LOG.info("moddyfriends: lobby: joining a friend's game");
        ServerData data = new ServerData(game.name(), address, ServerData.Type.OTHER);
        ConnectScreen.startConnecting(from, mc, ServerAddress.parseString(address), data, false, null);
    }
}
