package moddyfriends;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import moddyfriends.ui.App;
import moddyfriends.ui.Ui;

/**
 * Paints every screen of the window offscreen (headless) into java/build/shots/NN-name.png, with the design's demo
 * content: the games, names and versions are made-up fixtures, the bundle is the newest real one, the faces come
 * from a made-up skin served by a fake network. Each picture also gets the 34 px title bar the design draws, so it
 * lines up with the design's 760x540 frames. The pictures are evidence for a person to look at; the checks here are
 * that every screen paints at the design's size, says what it should, and has its default button.
 */
public class ShotsTest extends T.Fixture {
    static final Path OUT = Path.of("java/build/shots");

    /** A made-up skin: a face of a few colours and a hat band, so nearest-neighbour scaling is visible. */
    static byte[] skin() throws Exception {
        return skin(0);
    }

    /** Skin {@code k}: the same face with another skin tone and hair (the friends list shows a few). */
    static byte[] skin(int k) throws Exception {
        int[] tone = {0xB98A62, 0xE0B48C, 0x8D5A3B, 0xF1C9A5}, hair = {0x6B4A2B, 0xD9A33A, 0x1E1A17, 0xA33A2A};
        BufferedImage s = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = s.createGraphics();
        g.setColor(new Color(tone[k % 4]));
        g.fillRect(8, 8, 8, 8);
        g.setColor(new Color(hair[k % 4]));
        g.fillRect(8, 8, 8, 2);
        g.setColor(Color.WHITE);
        g.fillRect(9, 12, 2, 1);
        g.fillRect(13, 12, 2, 1);
        g.setColor(new Color(0x3B2A7A));
        g.fillRect(10, 12, 1, 1);
        g.fillRect(13, 12, 1, 1);
        g.setColor(new Color(0x7A4A30));
        g.fillRect(11, 14, 2, 1);
        g.setColor(new Color(k == 0 ? 0xC0392B : k == 1 ? 0x2E86C1 : k == 2 ? 0x27AE60 : 0x8E44AD));
        g.fillRect(40, 8, 8, 1);                                  // the hat layer: a band over the hair
        g.dispose();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(s, "png", b);
        return b.toByteArray();
    }

    World w;
    App app;
    Path mc;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        w = new World(tmp);
        String tex = "https://textures.minecraft.net/texture/0123456789abcdef0123456789abcdef";
        w.blobs.put(tex, skin());
        String textures = Base64.getEncoder().encodeToString(Json.compact(Json.obj("textures", Json.obj("SKIN",
                Json.obj("url", tex.replace("https:", "http:"))))).getBytes(StandardCharsets.UTF_8));
        w.blobs.put("https://sessionserver.mojang.com/session/minecraft/profile/" + World.UUID, Json.compact(Json.obj(
                "id", World.UUID, "name", "ExamplePlayer", "properties", List.of(Json.obj("name", "textures", "value", textures))))
                .getBytes(StandardCharsets.UTF_8));
        mc = tmp.resolve("minecraft");
        Path cf = tmp.resolve("curseforge"), pr = tmp.resolve("prism"), mr = tmp.resolve("modrinth/profiles");
        Path pack = World.curseforge(cf, "My Adventure Pack", "1.21.8", "21.8.57");
        Files.write(pack.resolve("mods/homemade.jar"), World.jar("homemade", "displayName=\"My Homemade Mod\"\n"));
        World.modrinthJson(mr, "Skyblock Tweaks", "1.21.1", "21.1.200");
        World.modrinthJson(mr, "Creative Builds", "1.21.3", "21.3.95");
        World.prism(pr, "Old Survival", "1.21.9", "21.9.16");
        Path official = tmp.resolve("official");
        Files.createDirectories(official.resolve("mods"));
        Files.createDirectories(mc);
        Files.writeString(mc.resolve("launcher_profiles.json"), Json.compact(Json.obj("profiles", Json.obj("moddy",
                Json.obj("name", "Moddy", "lastVersionId", "neoforge-21.8.57", "gameDir", official.toString())))));
        Core.Context ctx = new Core.Context();
        ctx.roots = List.of(new Instances.Root("CurseForge", cf), new Instances.Root("Modrinth App", mr), new Instances.Root("Prism", pr));
        ctx.bundles = Bundle.folder(T.root().resolve("bundles"));
        ctx.cache = null;
        ctx.checkLauncher = false;
        app = new App(w, ctx, mc);
        app.javaLine = "Running on Java 21 from your Minecraft Launcher. Nothing else to install.";
        app.friendsFile = tmp.resolve("friends/friends.json");
        // Fix my setup lists what this installer made: the host's pack and a guest profile
        State.write(pack, Json.obj("role", "host", "bundle", "2026-12-02.2", "mc", "1.21.8", "neoforge", "21.8.57",
                "host", Json.obj("name", "ExamplePlayer", "uuid", World.UUID), "moddy", "1.0.9", "worlds", List.of(),
                "profile", null, "files", List.of(), "replaced", List.of()));

    }

    static void layout(Component c) {
        if (c instanceof Container) {
            ((Container) c).doLayout();
            for (Component k : ((Container) c).getComponents()) layout(k);
        }
    }

    /** The window's content at the design's size, under a drawing of the design's title bar. */
    BufferedImage paint() {
        JComponent root = app.root();
        root.setSize(App.W, App.H);
        layout(root);
        layout(root);
        BufferedImage img = new BufferedImage(App.W, App.H + 34, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setClip(new RoundRectangle2D.Float(0, 0, App.W, App.H + 34, 20, 20));
        g.setColor(Ui.CHROME);
        g.fillRect(0, 0, App.W, 34);
        g.setColor(Ui.LINE);
        g.fillRect(0, 33, App.W, 1);
        g.setFont(Ui.font(12.5f, false));
        g.setColor(Ui.CHROME_INK);
        String t = "Moddy: Play with Friends";
        g.drawString(t, (App.W - g.getFontMetrics().stringWidth(t)) / 2, 22);
        Graphics2D c = (Graphics2D) g.create(0, 34, App.W, App.H);
        root.printAll(c);
        c.dispose();
        g.setClip(null);
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(new Color(0xCFCBC3));
        g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, App.W - 1, App.H + 33, 20, 20));
        g.dispose();
        return img;
    }

    final List<String> written = new ArrayList<>();

    void shot(int n, String name) throws Exception {
        Files.createDirectories(OUT);
        Path p = OUT.resolve(String.format(java.util.Locale.ROOT, "%02d-%s.png", n, name));
        BufferedImage img = paint();
        T.eq(App.W, img.getWidth());
        T.eq(540, img.getHeight());
        ImageIO.write(img, "png", p.toFile());
        written.add(p.toString());
    }

    /** Presses the button or link named {@code text} on {@code c}. */
    static boolean click(Component c, String text) {
        if (c instanceof javax.swing.AbstractButton && text.equals(((javax.swing.AbstractButton) c).getText())) {
            ((javax.swing.AbstractButton) c).doClick();
            return true;
        }
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) if (click(k, text)) return true;
        return false;
    }

    /** All the text a screen shows, to check its words. */
    static String words(Component c) {
        StringBuilder b = new StringBuilder();
        if (c instanceof Ui.Text && c.isVisible()) b.append(((Ui.Text) c).plainText()).append('\n');
        if (c instanceof javax.swing.AbstractButton && c.isVisible()) b.append(((javax.swing.AbstractButton) c).getText()).append('\n');
        if (c instanceof javax.swing.text.JTextComponent) b.append(((javax.swing.text.JTextComponent) c).getText()).append('\n');
        if (c instanceof Container && c.isVisible()) for (Component k : ((Container) c).getComponents()) b.append(words(k));
        return b.toString();
    }

    String screen() {
        for (Component c : app.root().getComponents()) if (c.isVisible()) return words(c);
        return "";
    }

    public void testEveryScreenPaints() throws Exception {
        if (!java.awt.GraphicsEnvironment.isHeadless()) throw new T.Skip("painted headless only");
        app.show(App.START);
        String s = screen();
        T.contains(s, "Let friends join my game");
        T.contains(s, "Add friends-only joining and voice chat to your Minecraft. Your friends get your mods automatically.");
        T.contains(s, "Join a friend's game");
        T.contains(s, "Use the invite a friend sent you. This sets up a separate game that matches theirs, and your own game "
                + "isn't changed.");
        T.contains(s, "Just install Moddy");
        T.contains(s, "Moddy on its own, for playing by yourself.");
        T.contains(s, "Fix my setup");
        shot(1, "start");

        app.show(App.HOST_PICK);
        s = screen();
        T.contains(s, "A new game made for you");
        T.contains(s, "My Adventure Pack");
        T.contains(s, "Full support");
        // F24: a game on a version NeoForge only ever had a test release for is greyed with one plain line, and any
        // other version Play with friends does not cover yet says it is not ready
        T.contains(s, "Old Survival");
        T.contains(s, "Minecraft 1.21.9 only ever had a test version of NeoForge, so Moddy can't be added to it.");
        T.contains(s, "Play with friends isn't ready for Minecraft 1.21.3 yet.");
        T.contains(s, "Friends only, no Moddy");                           // 1.21.1: Moddy Friends, no Moddy release
        T.check(!s.contains("Not supported"), "no technical reason on the screen");
        T.check(!"Old Survival".equals(((Instances.Instance) get("chosen")).name), "the beta-only game is not chosen");
        T.check(!row("Old Survival").isEnabled(), "the beta-only game's row cannot be picked");
        shot(2, "host-choose-your-game");
        layout(app.root());
        javax.swing.JViewport vp = scroller(app.root()).getViewport();
        vp.setViewPosition(new java.awt.Point(0, Math.max(0,
                vp.getView().getPreferredSize().height - vp.getExtentSize().height)));
        shot(28, "host-choose-your-game-greyed");

        set("chosen", find("My Adventure Pack"));
        set("hostNameText", "ExamplePlayer");
        set("who", Json.obj("name", "ExamplePlayer", "uuid", World.UUID));
        set("hostFace", Skins.face(w, World.UUID));
        set("nameState", 2);
        app.show(App.HOST_NAME);
        s = screen();
        T.contains(s, "Found");
        T.contains(s, "Moddy the Wish Watch " + newestModdy());  // the newest bundle's, which moves
        T.contains(s, "Moddy Worlds: the Isle");
        shot(3, "host-name-and-mods");

        Core.HostPlan plan = Core.planHost(Bundle.newestLocal(Bundle.folder(T.root().resolve("bundles"))), find("My Adventure Pack"),
                true, List.of(), x -> {});
        Core.sign(plan, Json.obj("name", "ExamplePlayer", "uuid", World.UUID));
        set("hostPlan", plan);
        app.show(App.HOST_INSTALL);
        App.Progress pr = progress();
        pr.fileDone(plan.specs.get(0).name);
        pr.fileDone(plan.specs.get(1).name);
        pr.fileDone(plan.specs.get(2).name);
        pr.fileDone(plan.specs.get(3).name);
        pr.progress(plan.specs.get(4).name, 21L << 20, 31L << 20);
        s = screen();
        T.contains(s, "Adding friend play to My Adventure Pack");
        T.contains(s, "e4all 2.5.5 downloaded and verified");
        T.contains(s, "AutoModpack 5.0.0-rc.7 downloaded and verified");
        T.contains(s, "Moddy Friends 0.2.0 downloaded and verified");     // the version ladder's full release
        T.contains(s, "Set e4all's Online Mode and what AutoModpack sends");
        T.contains(s, "Downloading Moddy: 21 of 31 MB");
        shot(4, "host-installing");

        app.show(App.HOST_DONE);
        T.contains(screen(), plan.link());
        T.contains(screen(), "Open your launcher, play My Adventure Pack, open a world and choose Open to LAN.");
        T.contains(screen(), "Open Your friends");
        T.contains(screen(), "AutoModpack gives them the rest of your mods and settings.");
        shot(5, "host-invite-friends");

        String code = Invite.encode(new Invite.Invitation("ExamplePlayer", World.UUID, "1.21.8", "21.8.57", "2026-12-04.1", "1.0.19",
                List.of("isle")));
        set("pasted", Invite.link(code));
        app.show(App.JOIN_PASTE);
        T.contains(screen(), "Paste the invite your friend sent you");
        shot(6, "join-paste-the-link");

        Core.Context ctx = (Core.Context) get("ctx");
        Core.JoinPlan jp = Core.planJoin(code, mc, w, ctx);
        set("joinPlan", jp);
        set("joinFace", Skins.face(w, World.UUID));
        app.show(App.JOIN_CHECK);
        s = screen();
        T.contains(s, "ExamplePlayer");
        T.contains(s, "e4all 2.5.5: joins ExamplePlayer's game");
        T.contains(s, "AutoModpack 5.0.0-rc.7: brings ExamplePlayer's other mods");
        T.contains(s, "Moddy Worlds: the Isle");
        T.contains(s, "First time: about");
        T.contains(s, "your own games, worlds and mods stay as they are");
        shot(7, "join-check-it");

        app.show(App.JOIN_INSTALL);
        pr = progress();
        pr.progress("Minecraft's files", 2, 2);
        pr.progress("The Launcher's Java", 61, 137);
        T.contains(screen(), "AutoModpack 5.0.0-rc.7");
        T.contains(screen(), "The Launcher's Java: 61 of 137 files");
        shot(8, "join-setting-up");

        app.show(App.JOIN_DONE);
        T.contains(screen(), "Play with ExamplePlayer");
        T.contains(screen(), "Ask ExamplePlayer to add your Java name to their friends list");
        T.contains(screen(), "Direct Connection");
        shot(9, "join-all-set");

        set("badLink", explain("the invitation code is cut short (copy the whole code, or the whole link)"));
        app.show(App.JOIN_BAD);
        T.contains(screen(), "This link is cut off");
        shot(10, "join-broken-link");

        set("badLink", explain("Minecraft 1.21.9 is not supported: no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9. Bundle "
                + "2026-12-04.1 covers 1.21.1, 1.21.4, 1.21.5, 1.21.6, 1.21.7, 1.21.8, 1.21.10, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3"));
        app.show(App.JOIN_BAD);
        T.contains(screen(), "no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9");
        shot(11, "join-unsupported-version");

    State.write(mc.resolve("instances/moddy-friends-exampleplayer-1.21.8"), Json.obj("role", "guest", "bundle", "2026-12-02.2",
                "mc", "1.21.8", "neoforge", "21.8.57", "host", Json.obj("name", "ExamplePlayer", "uuid", World.UUID), "moddy", "1.0.17",
                "worlds", List.of("isle"), "profile", "moddy-friends-exampleplayer-1.21.8", "files", List.of(), "replaced", List.of()));
        set("installs", null);
        app.show(App.FIX);
        s = screen();
        T.contains(s, "My Adventure Pack");
        T.contains(s, "Play with ExamplePlayer");
        T.contains(s, "joined ExamplePlayer");
        shot(12, "fix-my-setup");
        set("fixOutcome", "Checked 3 files in My Adventure Pack.\u0000Simple Voice Chat was missing and is back.\u0000Nothing else was changed.");
        app.show(App.FIX);
        T.contains(screen(), "Simple Voice Chat was missing and is back.");
        shot(13, "fix-my-setup-done");

        // F24: an install on a beta-only version (an older bundle offered 1.21.6) is greyed with its line; it cannot be
        // fixed, and it can still be removed
        Path beta = mc.resolve("instances/moddy-friends-exampleplayer-1.21.6");
        State.write(beta, Json.obj("role", "guest", "bundle", "2026-12-04.1", "mc", "1.21.6", "neoforge", "21.6.20-beta",
                "host", Json.obj("name", "BlockBuilder42", "uuid", "11111111111111111111111111111111"), "moddy", null,
                "worlds", List.of(), "profile", "moddy-friends-exampleplayer-1.21.6", "files", List.of(), "replaced", List.of()));
        set("installs", null);
        set("fixChosen", null);
        set("fixOutcome", null);
        app.show(App.FIX);
        s = screen();
        T.contains(s, "Play with BlockBuilder42");
        T.contains(s, "Minecraft 1.21.6 only ever had a test version of NeoForge, so Moddy can't be added to it.");
        T.check(row("Play with BlockBuilder42").dim, "the beta-only install is greyed");
        T.check(!row("Play with ExamplePlayer").dim, "the others are not");
        shot(27, "fix-my-setup-beta-only");
        click(app.root(), "Play with BlockBuilder42");
        T.check(!button("Check and fix").isEnabled(), "a beta-only install cannot be fixed");
        T.check(button("Remove friend play from this game…").isEnabled(), "and can still be removed");
        try (var walk = Files.walk(beta)) {
            for (Path q : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(q);
        }
        set("installs", null);
        set("fixChosen", null);

        // Your friends: empty, then a list with faces, a name typed and found, and what Add said
        app.show(App.START);
        T.contains(screen(), "Your friends");
        app.show(App.FRIENDS);
        s = screen();
        T.contains(s, "Only the friends on this list can join the games you host.");
        T.contains(s, "No friends yet.");
        shot(17, "friends-empty");
        Path ff = app.friendsFile;
        String[][] pals = {{"BlockBuilder42", "11111111111111111111111111111111", "2026-11-28T16:02:11Z"},
                {"ExamplePlayer", World.UUID, "2026-12-01T09:30:00Z"},
                {"skycrafter_7", "22222222222222222222222222222222", "2026-12-03T18:45:52Z"}};
        @SuppressWarnings("unchecked")
        Map<String, BufferedImage> faces = (Map<String, BufferedImage>) get("faces");
        @SuppressWarnings("unchecked")
        java.util.Set<String> asked = (java.util.Set<String>) get("facesAsked");
        for (int k = 0; k < pals.length; k++) {
            FriendList.add(ff, pals[k][1], pals[k][0], pals[k][2]);
            faces.put(pals[k][1], Skins.faceOf(skin(k)));
            asked.add(pals[k][1]);
        }
        set("friendText", "RedstoneRuby");
        set("friendWho", Json.obj("name", "RedstoneRuby", "uuid", "33333333333333333333333333333333"));
        set("friendFace", Skins.faceOf(skin(3)));
        set("friendState", 2);
        set("friendsSaid", new String[]{"done", "Added skycrafter_7 to your friends."});
        set("friendChosen", "22222222222222222222222222222222");
        app.show(App.FRIENDS);
        s = screen();
        T.contains(s, "3 friends");
        T.contains(s, "BlockBuilder42");
        T.contains(s, "On your list since 2026-12-03");
        T.contains(s, "Found");
        T.contains(s, "Added skycrafter_7 to your friends.");
        shot(18, "friends-list");
        set("friendText", "Skycrafterr");
        set("friendWho", null);
        set("friendFace", null);
        set("friendState", 3);
        set("friendsSaid", null);
        set("friendChosen", null);
        app.show(App.FRIENDS);
        T.contains(screen(), "No Java account has this name");
        shot(19, "friends-no-such-account");

        // Let friends join my game, with no NeoForge game here: a new one made for you (#22)
        set("found", new ArrayList<Instances.Instance>());
        set("chosen", null);
        app.show(App.HOST_PICK);
        s = screen();
        T.contains(s, "No NeoForge game here can host yet, so a new one is made for you");
        T.contains(s, "A new game made for you");
        T.contains(s, "its own profile, \"Play with friends\"");
        T.check(get("chosen") == get("newGame"), "the new game is chosen");
        shot(20, "host-no-game-a-new-one");
        Core.HostPlan np = Core.planHostNew(Bundle.newestLocal(Bundle.folder(T.root().resolve("bundles"))), "1.21.8", mc, true,
                List.of(), x -> {});
        Core.sign(np, Json.obj("name", "ExamplePlayer", "uuid", World.UUID));
        set("hostPlan", np);
        app.show(App.HOST_INSTALL);
        pr = progress();
        pr.progress("Minecraft's files", 2, 2);
        pr.progress("NeoForge's installer", 0, 0);
        s = screen();
        T.contains(s, "Making your new game");
        T.contains(s, "NeoForge 21.8.57");
        T.contains(s, "The profile \"Play with friends\"");
        shot(21, "host-making-a-new-game");
        app.show(App.HOST_DONE);
        T.contains(screen(), "Open the Minecraft Launcher, pick Play with friends, press Play, open a world and choose Open to LAN.");
        shot(22, "host-new-game-invite-friends");

        // Just install Moddy
        app.show(App.SOLO_PICK);
        s = screen();
        T.contains(s, "Just install Moddy");
        T.contains(s, "Minecraft 1.21.8");
        T.contains(s, "Minecraft 26.3");
        T.contains(s, "Also Play with friends");
        T.eq("26.3", get("soloMc"));                                  // the newest that also has Play with friends
        shot(23, "solo-choose-a-version");
        Core.SoloPlan sp = Core.planSolo(Bundle.newestLocal(Bundle.folder(T.root().resolve("bundles"))), "1.21.8", mc);
        set("soloPlan", sp);
        app.show(App.SOLO_INSTALL);
        pr = progress();
        pr.progress("Minecraft's files", 2, 2);
        pr.progress("The Launcher's Java", 61, 137);
        s = screen();
        T.contains(s, "Setting up Moddy");
        T.contains(s, "Moddy the Wish Watch " + newestModdy());  // the newest bundle's, which moves
        T.notContains(s, "e4all");
        shot(24, "solo-setting-up");
        app.show(App.SOLO_DONE);
        T.contains(screen(), "pick Moddy and press Play");
        shot(25, "solo-all-set");

        // join <code> from the command line: a hostile code opens the window at what is wrong, and nothing is written
        app.openJoin("https://example.invalid/../../x?i=%00;rm -rf /");
        T.eq(App.JOIN_BAD, get("showing"));
        shot(26, "join-from-the-command-line-refused");
        System.out.println("      screenshots: " + OUT.toAbsolutePath());
    }

    static <C extends Component> C component(Component c, Class<C> type, String text) {
        if (type.isInstance(c) && (text == null || text.equals(((javax.swing.AbstractButton) c).getText()))) return type.cast(c);
        if (c instanceof Container && c.isVisible())
            for (Component k : ((Container) c).getComponents()) {
                C f = component(k, type, text);
                if (f != null) return f;
            }
        return null;
    }

    static boolean same(BufferedImage a, BufferedImage b) {
        for (int y = 0; y < a.getHeight(); y++) for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) return false;
        return true;
    }

    /** Keyboard focus draws a ring and Alt underlines the mnemonic letters; a click's focus, and no Alt, show neither. */
    public void testKeyboardFocusAndMnemonicsPaint() throws Exception {
        if (!java.awt.GraphicsEnvironment.isHeadless()) throw new T.Skip("painted headless only");
        try {
            app.show(App.START);
            BufferedImage plain = paint();
            Ui.pretendAlt = true;
            T.check(!same(plain, paint()), "Alt underlines the mnemonic letters on Start");
            Ui.pretendFocus = component(app.root(), Ui.Card.class, "Let friends join my game");
            T.check(Ui.pretendFocus != null, "the first card");
            shot(14, "start-keyboard-focus-and-alt");

            Ui.pretendAlt = false;
            Ui.pretendFocus = null;
            app.show(App.HOST_PICK);
            Ui.RadioRow row = component(app.root(), Ui.RadioRow.class, "Moddy");
            T.check(row != null && row.isSelected(), "the first supported game is chosen");
            BufferedImage chosen = paint();
            Ui.pretendFocus = row;
            BufferedImage ringed = paint();
            T.check(!same(chosen, ringed), "keyboard focus on the chosen row draws a ring");
            // the ring is inside the row: nothing outside its bounds changes (no outline around it)
            java.awt.Point at = javax.swing.SwingUtilities.convertPoint(row, 0, 0, app.root());
            for (int y = 0; y < App.H; y++)
                for (int x = 0; x < App.W; x++) {
                    boolean inside = x >= at.x && x < at.x + row.getWidth() && y >= at.y && y < at.y + row.getHeight();
                    if (!inside) T.eq(chosen.getRGB(x, y + 34), ringed.getRGB(x, y + 34));
                }
            shot(15, "host-keyboard-focus-on-the-chosen-row");
            Ui.pretendFocus = component(app.root(), Ui.Btn.class, "Next");
            Ui.pretendAlt = true;
            shot(16, "host-keyboard-focus-on-next-and-alt");
        } finally {
            Ui.pretendAlt = false;
            Ui.pretendFocus = null;
        }
    }

    /** Every screen with a primary button makes it the default (Enter), and every button has a mnemonic. */
    public void testDefaultButtonsAndMnemonics() throws Exception {
        set("chosen", find("My Adventure Pack"));
        set("who", Json.obj("name", "ExamplePlayer", "uuid", World.UUID));
        set("nameState", 2);
        set("friendState", 2);
        set("friendWho", Json.obj("name", "ExamplePlayer", "uuid", World.UUID));
        for (String sc : List.of(App.START, App.HOST_PICK, App.HOST_NAME, App.JOIN_PASTE, App.FIX, App.FRIENDS, App.SOLO_PICK)) {
            app.show(sc);
            Component card = null;
            for (Component c : app.root().getComponents()) if (c.isVisible()) card = c;
            Object def = ((JComponent) card).getClientProperty("default");
            if (!sc.equals(App.START)) T.check(def instanceof Ui.Btn && ((Ui.Btn) def).isEnabled(), sc + " has an enabled default button");
            checkMnemonics(card, sc);
        }
    }

    static void checkMnemonics(Component c, String where) {
        if (c instanceof Ui.Btn) T.check(((Ui.Btn) c).getMnemonic() != 0, where + ": " + ((Ui.Btn) c).getText() + " has a mnemonic");
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) checkMnemonics(k, where);
    }

    /** An old 64x32 skin whose hat area is solid black shows its face, as Minecraft draws it. */
    public void testAnOldSkinsSolidHatIsNotDrawn() throws Exception {
        BufferedImage s = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = s.createGraphics();
        g.setColor(new Color(0x336699));
        g.fillRect(8, 8, 8, 8);
        g.dispose();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(s, "png", b);
        T.eq(0xff336699, Skins.faceOf(b.toByteArray()).getRGB(3, 3));
    }

    /** Minecraft judges an old skin's whole overlay half (x 32-64, y 0-32), not only the hat: one see-through pixel
     *  anywhere in it means the hat is drawn. Notch's skin, solid there with an all-black hat, is the other case. */
    public void testAnOldSkinsHatIsDrawnWhenItsOverlayHalfHasATransparentPixel() throws Exception {
        BufferedImage s = new BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = s.createGraphics();
        g.setColor(new Color(0x336699));
        g.fillRect(0, 0, 64, 32);
        g.setColor(new Color(0xC0392B));
        g.fillRect(40, 8, 8, 8);                                   // a solid red hat over the face
        g.dispose();
        s.setRGB(50, 20, 0x00000000);                              // one see-through pixel below the hat
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(s, "png", b);
        T.eq(0xffc0392b, Skins.faceOf(b.toByteArray()).getRGB(3, 3));
        s.setRGB(50, 20, 0xff336699);                              // no see-through pixel: the hat is not drawn
        b.reset();
        ImageIO.write(s, "png", b);
        T.eq(0xff336699, Skins.faceOf(b.toByteArray()).getRGB(3, 3));
    }

    public void testExplainGivesAPlayersWords() {
        T.eq("This link is cut off", explain("this is not an invitation code (it does not decode); copy the whole code")[0]);
        T.eq("This invitation needs a newer installer", explain("this invitation needs a newer installer")[0]);
        T.eq("This invitation can't be used", explain("the invitation names a world twice")[0]);
    }

    public void testTheFaceIsTheSkinsFaceWithItsHat() throws Exception {
        BufferedImage f = Skins.faceOf(skin());
        T.eq(8, f.getWidth());
        T.eq(0xffc0392b, f.getRGB(0, 0));                       // the hat band is drawn over the hair
        T.eq(0xff6b4a2b, f.getRGB(0, 1));
        T.eq(0xffffffff, f.getRGB(1, 4));
        T.eq(null, Skins.face(w, "not-a-uuid"));
        T.eq(null, Skins.skinUrl(Json.obj("properties", List.of(Json.obj("name", "textures", "value", Base64.getEncoder()
                .encodeToString("{\"textures\":{\"SKIN\":{\"url\":\"https://evil.example/x.png\"}}}".getBytes(StandardCharsets.UTF_8)))))));
    }

    // ── reaching into the app for a screen's state (the window is built from these) ──────────────────────────────

    static String[] explain(String m) {
        try {
            var meth = App.class.getDeclaredMethod("explain", String.class);
            meth.setAccessible(true);
            return (String[]) meth.invoke(null, m);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    Instances.Instance find(String name) {
        for (Instances.Instance i : Instances.discover(mc, ((Core.Context) get("ctx")).roots)) if (i.name.equals(name)) return i;
        throw new AssertionError("no instance " + name);
    }

    App.Progress progress() {
        return (App.Progress) get("progress");
    }

    Object get(String f) {
        try {
            var fld = App.class.getDeclaredField(f);
            fld.setAccessible(true);
            return fld.get(app);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    void set(String f, Object v) {
        try {
            var fld = App.class.getDeclaredField(f);
            fld.setAccessible(true);
            fld.set(app, v);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** The button (or link, or list row) on the screen whose text is {@code text}. */
    javax.swing.AbstractButton button(String text) {
        javax.swing.AbstractButton b = findButton(app.root(), text);
        if (b == null) throw new AssertionError("no button " + text);
        return b;
    }

    static javax.swing.AbstractButton findButton(Component c, String text) {
        if (!c.isVisible()) return null;
        if (c instanceof javax.swing.AbstractButton && text.equals(((javax.swing.AbstractButton) c).getText()))
            return (javax.swing.AbstractButton) c;
        if (c instanceof Container)
            for (Component k : ((Container) c).getComponents()) {
                javax.swing.AbstractButton b = findButton(k, text);
                if (b != null) return b;
            }
        return null;
    }

    Ui.RadioRow row(String name) {
        return (Ui.RadioRow) button(name);
    }

    static javax.swing.JScrollPane scroller(Component c) {
        if (c instanceof javax.swing.JScrollPane && c.isVisible()) return (javax.swing.JScrollPane) c;
        if (c instanceof Container)
            for (Component k : ((Container) c).getComponents()) {
                javax.swing.JScrollPane sp = scroller(k);
                if (sp != null) return sp;
            }
        return null;
    }

    /** Moddy's version for 1.21.8 in the newest committed bundle: the screens show it, and a pin bump moves it. */
    private static String newestModdy() {
        Map<String, Object> b = Bundle.newestLocal(Bundle.folder(T.root().resolve("bundles")));
        Map<String, Object> v = Json.map(Json.map(b.get("versions")).get("1.21.8"));
        return (String) Json.map(Json.map(v.get("moddy")).get("release")).get("version");
    }
}
