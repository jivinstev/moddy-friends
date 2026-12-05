package moddyfriends.mod.client;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import moddyfriends.mod.E4allBridge;
import moddyfriends.mod.HostGuard;
import moddyfriends.mod.Hosting;
import moddyfriends.mod.core.FriendsFile;
import moddyfriends.mod.core.Lobby;
import moddyfriends.mod.core.LobbySettings;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The friends list in the game: each friend's face and name with a Remove button, Add by name (looked up through
 * Minecraft's own profile lookup), and Copy invite while the world is open to friends. Plain words for a child.
 */
public final class FriendsScreen extends Screen {
    private static final int ROW = 24;
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFFA0A0A0, RED = 0xFFFF6060, GREEN = 0xFF80FF80;

    private final Screen back;
    private FriendsFile.Snapshot list;
    private int page;
    private EditBox nameBox;
    private Button addButton;
    private String status = "";
    private int statusColor = GREY;
    private boolean busy;

    public FriendsScreen(Screen back) {
        super(Component.literal("Friends"));
        this.back = back;
    }

    private int perPage() {
        return Math.max(1, (this.height - 44 - 110) / ROW);
    }

    @Override
    protected void init() {
        list = FriendsFile.read(HostGuard.friendsFile());
        int cx = this.width / 2;
        List<FriendsFile.Friend> fs = list.friends();
        int pages = Math.max(1, (fs.size() + perPage() - 1) / perPage());
        page = Math.min(page, pages - 1);
        int y = 44;
        for (int k = page * perPage(); k < Math.min(fs.size(), (page + 1) * perPage()); k++) {
            FriendsFile.Friend f = fs.get(k);
            addRenderableWidget(Button.builder(Component.literal("Remove"), b -> remove(f)).bounds(cx + 70, y + 2, 80, 20).build());
            y += ROW;
        }
        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), b -> { page--; rebuildWidgets(); })
                    .bounds(cx - 155, this.height - 104, 20, 20).build()).active = page > 0;
            addRenderableWidget(Button.builder(Component.literal(">"), b -> { page++; rebuildWidgets(); })
                    .bounds(cx + 135, this.height - 104, 20, 20).build()).active = page < pages - 1;
        }
        boolean listed = LobbyClient.listed();
        addRenderableWidget(Button.builder(Component.literal("Let my friends see when I'm playing: " + (listed ? "On" : "Off")),
                b -> setListed(!listed)).bounds(cx - 130, this.height - 102, 260, 20)
                .tooltip(Tooltip.create(Component.literal(listed
                        ? "Friends who have you on their list too see your game in their Multiplayer screen, and can join it."
                        : "Your game isn't shown to anyone. Friends can still join with your invite.")))
                .build());
        nameBox = new EditBox(this.font, cx - 155, this.height - 76, 200, 20, Component.literal("Friend's Minecraft name"));
        nameBox.setMaxLength(16);
        nameBox.setHint(Component.literal("Friend's Minecraft name"));
        addRenderableWidget(nameBox);
        addButton = addRenderableWidget(Button.builder(Component.literal("Add friend"), b -> add())
                .bounds(cx + 50, this.height - 76, 105, 20).build());
        boolean readable = list.readable();
        nameBox.setEditable(readable && !busy);
        addButton.active = readable && !busy;
        String invite = Hosting.currentInvite();
        if (invite != null) {
            addRenderableWidget(Button.builder(Component.literal("Copy invite"), b -> ClientEvents.copyInvite(this.minecraft, b))
                    .bounds(cx - 155, this.height - 28, 150, 20).build());
        }
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(invite != null ? cx + 5 : cx - 75, this.height - 28, 150, 20).build());
        if (!readable) setStatus("Your friends list can't be read (" + list.problem() + "). Nobody else can join until it's fixed.", RED);
    }

    private void setListed(boolean on) {
        try {
            LobbySettings.write(LobbySettings.path(HostGuard.friendsFile()), on);
            E4allBridge.LOG.info("moddyfriends: lobby: show-when-playing set {}", on ? "on" : "off");
            setStatus(on ? "Friends who have you on their list will see when you're playing." : "Your game won't be shown to friends.", GREY);
        } catch (IOException e) {
            setStatus("Couldn't change that setting: " + e.getMessage(), RED);
        }
        rebuildWidgets();
    }

    private void setStatus(String s, int color) {
        status = s;
        statusColor = color;
    }

    private void add() {
        String name = nameBox.getValue().trim();
        if (!name.matches("[A-Za-z0-9_]{3,16}")) {
            setStatus("A Minecraft name is 3 to 16 letters, numbers or _.", RED);
            return;
        }
        busy = true;
        addButton.active = false;
        setStatus("Checking " + name + "...", GREY);
        Profiles.lookup(name, r -> {
            busy = false;
            switch (r.found()) {
                case FOUND -> {
                    if (r.id().version() != 4) {
                        setStatus(r.name() + " isn't a Java account that can join.", RED);
                        break;
                    }
                    try {
                        FriendsFile.add(HostGuard.friendsFile(), FriendsFile.hex(r.id()), r.name(), Instant.now());
                        E4allBridge.LOG.info("moddyfriends: added a friend by name");
                        setStatus("Found " + r.name() + ". They're on your friends list now.", GREEN);
                        nameBox.setValue("");
                    } catch (IOException e) {
                        setStatus("Couldn't add " + r.name() + ": " + e.getMessage(), RED);
                    }
                }
                case NO_SUCH_ACCOUNT -> setStatus("No Java account has the name " + name + ". Check the spelling.", RED);
                default -> setStatus("Couldn't reach Mojang to check " + name + ". Check the internet and try again.", RED);
            }
            if (this.minecraft != null && this.minecraft.gui.screen() == this) rebuildWidgets();
        });
    }

    private void remove(FriendsFile.Friend f) {
        try {
            FriendsFile.remove(HostGuard.friendsFile(), f.uuid());
            E4allBridge.LOG.info("moddyfriends: removed a friend");
            setStatus("Removed " + f.name() + ".", GREY);
        } catch (IOException e) {
            setStatus("Couldn't remove " + f.name() + ": " + e.getMessage(), RED);
        }
        rebuildWidgets();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partial) {
        super.extractRenderState(g, mouseX, mouseY, partial);
        int cx = this.width / 2;
        g.centeredText(this.font, this.title, cx, 12, WHITE);
        g.centeredText(this.font, Component.literal("Only the people on this list can join your game."), cx, 26, GREY);
        List<FriendsFile.Friend> fs = list.friends();
        if (list.readable() && fs.isEmpty()) {
            g.centeredText(this.font, Component.literal("No friends yet. Type a friend's Minecraft name below."), cx, 60, GREY);
        }
        int y = 44;
        List<Lobby.Shown> playing = FriendsPlaying.shown();
        for (int k = page * perPage(); k < Math.min(fs.size(), (page + 1) * perPage()); k++) {
            FriendsFile.Friend f = fs.get(k);
            PlayerFaceExtractor.extractRenderState(g, Profiles.skin(f.uuid()), cx - 150, y + 2, 20);
            g.text(this.font, f.name(), cx - 122, y + 8, WHITE);
            Lobby.Shown game = null;
            for (Lobby.Shown sh : playing) if (sh.game().host().equals(f.uuid())) game = sh;
            if (game != null) {
                g.text(this.font, game.joinable() ? "playing now" : Lobby.versionLine(game), cx - 122 + this.font.width(f.name()) + 6,
                        y + 8, game.joinable() ? GREEN : GREY);
            } else if (mouseX >= cx - 150 && mouseX < cx + 66 && mouseY >= y && mouseY < y + ROW) {
                // asked about a friend who is not shown: one answer, whatever the reason
                g.setTooltipForNextFrame(this.font, Component.literal(Lobby.notHosting(f.name())), mouseX, mouseY);
            }
            y += ROW;
        }
        if (!status.isEmpty()) g.centeredText(this.font, Component.literal(status), cx, this.height - 48, statusColor);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(back);
    }
}
