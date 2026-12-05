package moddyfriends.ui;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import moddyfriends.Bundle;
import moddyfriends.Core;
import moddyfriends.Feedback;
import moddyfriends.Files2;
import moddyfriends.Game;
import moddyfriends.HttpNet;
import moddyfriends.Instances;
import moddyfriends.Invite;
import moddyfriends.JavaFinder;
import moddyfriends.FriendList;
import moddyfriends.Json;
import moddyfriends.Net;
import moddyfriends.Refuse;
import moddyfriends.Skins;
import moddyfriends.State;

import static moddyfriends.ui.Ui.*;

/**
 * The windowed installer: one window, a CardLayout of the approved design's screens (Start; Host: choose your game,
 * name and mods, installing, invite friends; Join: paste the link, check it, setting up, all set, a broken link; Just
 * Moddy: choose a version, setting up, all set; Fix my setup; Your friends). Every decision is the core's (Core, Invite, Bundle), the same as the command line's; this class only asks
 * and shows. Work runs off the event thread, with progress and Cancel.
 */
public final class App {
    public static final String START = "start", HOST_PICK = "host-pick", HOST_NAME = "host-name", HOST_INSTALL = "host-install",
            HOST_DONE = "host-done", JOIN_PASTE = "join-paste", JOIN_CHECK = "join-check", JOIN_INSTALL = "join-install",
            JOIN_DONE = "join-done", JOIN_BAD = "join-bad", FIX = "fix", FRIENDS = "friends", SOLO_PICK = "solo-pick",
            SOLO_INSTALL = "solo-install", SOLO_DONE = "solo-done";
    public static final List<String> HOST_STEPS = List.of("Choose your game", "Your name and mods", "Install", "Invite friends");
    public static final List<String> JOIN_STEPS = List.of("Paste the invitation", "Check it", "Set up");
    public static final List<String> SOLO_STEPS = List.of("Choose a version", "Set up", "Play");
    public static final int W = 760, H = 506;          // the design's 760x540, less its 34 px drawing of a title bar

    final Net net;
    final Core.Context ctx;
    final Path mcdir;
    final JPanel cards = new JPanel(new CardLayout());
    final Map<String, JPanel> screens = new LinkedHashMap<>();
    JFrame frame;
    String showing = START;

    // state the screens share
    Map<String, Object> bundle;
    List<Instances.Instance> found;
    Instances.Instance chosen;
    String hostNameText = "";
    Map<String, Object> who;
    BufferedImage hostFace;
    Core.HostPlan hostPlan;
    String pasted = "";
    Core.JoinPlan joinPlan;
    BufferedImage joinFace;
    String[] badLink;
    Work running;
    /** The Java line on Start; null: worked out from the Java running this. */
    public String javaLine;
    /** The friends list this window shows and changes (F13); null: this computer user's ({@link FriendList#defaultPath()}). */
    public Path friendsFile;

    public App(Net net, Core.Context ctx, Path mcdir) {
        this.net = net;
        this.ctx = ctx;
        this.mcdir = mcdir;
        cards.setBackground(WHITE);
        for (String s : List.of(START, HOST_PICK, HOST_NAME, HOST_INSTALL, HOST_DONE, JOIN_PASTE, JOIN_CHECK, JOIN_INSTALL,
                JOIN_DONE, JOIN_BAD, FIX, FRIENDS, SOLO_PICK, SOLO_INSTALL, SOLO_DONE)) {
            JPanel p = new JPanel(new BorderLayout());
            p.setBackground(WHITE);
            screens.put(s, p);
            cards.add(p, s);
        }
        cards.setPreferredSize(new Dimension(W, H));
    }

    /**
     * Opens the window (the event thread). {@code code}: an invitation (from {@code join <code>} or a link): the window
     * checks it at once and opens at its confirmation, or at what is wrong with it.
     */
    public static void open(String code) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception e) {
            // the cross-platform look: everything visible is painted here anyway
        }
        Ui.watchInput();
        Core.Context ctx = new Core.Context();
        HttpNet net = new HttpNet();
        App app = new App(net, ctx, Core.defaultMcdir());
        JFrame f = new JFrame("Moddy: Play with Friends");
        app.frame = f;
        f.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        f.setContentPane(app.cards);
        f.pack();
        f.setMinimumSize(f.getSize());
        f.setLocationRelativeTo(null);
        if (code != null && !code.isBlank()) app.openJoin(code);
        else app.show(START);
        f.setVisible(true);
    }

    public JComponent root() {
        return cards;
    }

    /** An invitation given on the command line: checked as untrusted text, then its confirmation (or why not). */
    public void openJoin(String code) {
        show(JOIN_PASTE);
        checkInvitation(code);
    }

    /** Builds screen {@code name} from the current state and shows it. */
    public void show(String name) {
        JPanel p = screens.get(name);
        p.removeAll();
        switch (name) {
            case START: start(p); break;
            case HOST_PICK: hostPick(p); break;
            case HOST_NAME: hostName(p); break;
            case HOST_INSTALL: hostInstall(p); break;
            case HOST_DONE: hostDone(p); break;
            case JOIN_PASTE: joinPaste(p); break;
            case JOIN_CHECK: joinCheck(p); break;
            case JOIN_INSTALL: joinInstall(p); break;
            case JOIN_DONE: joinDone(p); break;
            case JOIN_BAD: joinBad(p); break;
            case FIX: fix(p); break;
            case FRIENDS: friends(p); break;
            case SOLO_PICK: soloPick(p); break;
            case SOLO_INSTALL: soloInstall(p); break;
            case SOLO_DONE: soloDone(p); break;
            default: break;
        }
        showing = name;
        ((CardLayout) cards.getLayout()).show(cards, name);
        p.revalidate();
        p.repaint();
        SwingUtilities.invokeLater(() -> {
            Component f = firstFocus.get(name);
            if (f != null) f.requestFocusInWindow();
        });
    }

    final Map<String, Component> firstFocus = new LinkedHashMap<>();

    // ── the frame of every screen ─────────────────────────────────────────────────────────────────────────────────

    /** The rail (or none), the body column, the footer with its buttons; the last primary button is the default. */
    Column frame(JPanel p, Column rail, Component left, Btn... buttons) {
        if (rail != null) p.add(rail, BorderLayout.WEST);
        Column body = new Column(14, new Insets(26, 30, 22, 30));
        body.setOpaque(false);
        p.add(body, BorderLayout.CENTER);
        JPanel foot = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(FOOTER);
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setColor(LINE);
                g.fillRect(0, 0, getWidth(), 1);
            }
        };
        foot.setPreferredSize(new Dimension(W, 60));
        Row right = new Row(10);
        right.setBorder(new javax.swing.border.EmptyBorder(0, 0, 0, 20));
        for (Btn b : buttons) if (b != null) right.add(b);
        foot.add(right, BorderLayout.EAST);
        if (left != null) {
            Row l = new Row(0);
            l.setBorder(new javax.swing.border.EmptyBorder(0, 20, 0, 0));
            l.add(left);
            foot.add(l, BorderLayout.WEST);
        }
        p.add(foot, BorderLayout.SOUTH);
        Btn def = null;
        for (Btn b : buttons) if (b != null && b.primary) def = b;
        Btn d = def;
        p.putClientProperty("default", d);
        if (frame != null) SwingUtilities.invokeLater(() -> frame.getRootPane().setDefaultButton(d));
        return body;
    }

    static Text label(String s) {
        return new Text(s, 13f, INK, true, 1.4f);
    }

    void browse(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
                Desktop.getDesktop().browse(new URI(url));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame, "Open this page in your browser:\n" + url);
        }
    }

    // ── Start ─────────────────────────────────────────────────────────────────────────────────────────────────────

    void start(JPanel p) {
        Btn close = new Btn("Close", false, KeyEvent.VK_C, e -> {
            if (frame != null) frame.dispose();
        });
        Row more = new Row(8);
        more.add(new Btn("Your friends", false, KeyEvent.VK_Y, e -> {
            friendsSaid = null;
            show(FRIENDS);
        }));
        more.add(new Btn("Fix my setup", false, KeyEvent.VK_F, e -> withBundle(false, () -> show(FIX))));
        Column b = frame(p, null, more, close);
        b.add(h1("Moddy for Minecraft"));
        Column choices = new Column(10, new Insets(0, 0, 0, 0));
        Card host = new Card("Let friends join my game", "Add friends-only joining and voice chat to your Minecraft. Your "
                + "friends get your mods automatically.", KeyEvent.VK_L, e -> {
                    found = null;
                    chosen = null;
                    withBundle(true, () -> show(HOST_PICK));
                });
        choices.add(host);
        choices.add(new Card("Join a friend's game", "Use the invite a friend sent you. This sets up a separate game that "
                + "matches theirs, and your own game isn't changed.", KeyEvent.VK_J, e -> {
                    if (pasted.isEmpty()) pasted = clipboardInvitation();
                    show(JOIN_PASTE);
                }));
        choices.add(new Card("Just install Moddy", "Moddy on its own, for playing by yourself.", KeyEvent.VK_M, e -> {
            soloMc = null;
            withBundle(true, () -> show(SOLO_PICK));
        }));
        b.add(choices);
        b.gapAbove(choices, 16);
        b.push();
        b.add(new MarkLine(Mark.DONE, List.of(plain(javaLine != null ? javaLine : javaLine())), 12.5f, MUTED, false, 8));
        firstFocus.put(START, host);
    }

    /** Two components side by side, each half the width, as tall as the taller (two small cards on Start). */
    static final class Pair extends JPanel implements Flow {
        final int gap;

        Pair(int gap, Component a, Component b) {
            super(null);
            this.gap = gap;
            setOpaque(false);
            add(a);
            add(b);
        }

        int half(int width) {
            return (width - gap) / 2;
        }

        @Override
        public int heightFor(int width) {
            int h = 0;
            for (Component c : getComponents()) h = Math.max(h, Ui.heightOf(c, half(width)));
            return h;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(400, heightFor(400));
        }

        @Override
        public void doLayout() {
            int w = half(getWidth()), h = getHeight();
            getComponent(0).setBounds(0, 0, w, h);
            getComponent(1).setBounds(getWidth() - w, 0, w, h);
        }
    }

    /** "Running on Java 21 from your Minecraft Launcher. Nothing else to install." for the Java running this. */
    static String javaLine() {
        int v = Runtime.version().feature();
        Path home = Path.of(System.getProperty("java.home"));
        String from = "";
        for (Object[] pl : JavaFinder.places()) {
            if (home.toAbsolutePath().normalize().startsWith(((Path) pl[1]).toAbsolutePath().normalize())) {
                String l = (String) pl[0];
                from = l.startsWith("the Minecraft Launcher") ? " from your Minecraft Launcher" : " from " + l;
                break;
            }
        }
        return "Running on Java " + v + from + ". Nothing else to install.";
    }

    String clipboardInvitation() {
        try {
            if (GraphicsEnvironment.isHeadless()) return "";
            Object o = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            String s = o instanceof String ? ((String) o).strip() : "";
            if (s.isEmpty() || s.length() >= 4096) return "";
            Invite.decode(s);                       // only a valid invitation is filled in
            return s;
        } catch (Exception e) {
            return "";
        }
    }

    // ── Host 1: choose your game ──────────────────────────────────────────────────────────────────────────────────

    /** Set once reading the bundle has failed, so Fix my setup asks the network once, not once per install. */
    boolean bundleFailed;

    /** The bundle, or null when none can be read (Fix my setup works without one). */
    Map<String, Object> bundleOrNull() {
        if (bundle == null && bundleFailed) return null;
        try {
            return bundle();
        } catch (Refuse r) {
            bundleFailed = true;
            return null;
        }
    }

    /** The bundle to install from (F27: the published current.json, downloaded once per window). */
    Map<String, Object> bundle() {
        if (bundle == null) bundle = Core.loadBundle(net, null, ctx.bundles);
        return bundle;
    }

    /**
     * Runs {@code then} once the bundle is read, reading it off the event thread (a download, F27). When it cannot be
     * read: {@code required} says why in a message and stays on Start; otherwise {@code then} runs without it.
     */
    void withBundle(boolean required, Runnable then) {
        if (bundle != null || (bundleFailed && !required)) {
            then.run();
            return;
        }
        Work w = new Work(null, () -> bundle = Core.loadBundle(net, null, ctx.bundles), then);
        w.onRefuse = m -> {
            bundleFailed = true;
            if (!required) {
                then.run();
                return;
            }
            if (frame != null)
                JOptionPane.showMessageDialog(frame, "<html><body style='width: 380px'>" + m.replace("&", "&amp;")
                                .replace("<", "&lt;").replace(">", "&gt;") + "</body></html>",
                        m.contains("needs a newer installer") ? "This installer needs an update" : "Moddy Friends needs the internet",
                        JOptionPane.WARNING_MESSAGE);
        };
        running = w;
        w.execute();
    }

    /** The new game host can make (#22): an instance that does not exist yet, chosen like any other on Host 1. */
    Instances.Instance newGame;

    Instances.Instance newGame() {
        if (newGame == null) {
            Map<String, Object> bd = bundle();
            List<String> vs = Invite.sortedMc(Json.map(bd.get("versions")).keySet());
            String mcv = vs.get(vs.size() - 1);
            Core.Target t = Core.hostTarget(mcdir, mcv);
            newGame = new Instances.Instance("Minecraft Launcher", t.name, t.dir, mcv,
                    (String) Bundle.version(bd, mcv).get("neoforge"), t.profile);
        }
        return newGame;
    }

    void hostPick(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(START));
        Btn next = new Btn("Next", true, KeyEvent.VK_N, e -> {
            if (chosen != null) show(HOST_NAME);
        });
        Column b = frame(p, rail(HOST_STEPS, 0, false), null, back, next);
        b.add(h1("Which game should your friends join?"));
        if (found == null) found = Instances.discover(mcdir, ctx.roots);
        Map<String, Object> bd = bundle();
        boolean any = false, made = false;
        for (Instances.Instance i : found) {
            any |= Core.hostable(bd, i);
            made |= Core.isHostGame(i.gameDir);
        }
        b.add(body(any ? "Your NeoForge games on this computer, or a new one made for you."
                : "No NeoForge game here can host yet, so a new one is made for you: NeoForge, the friends mods and Moddy, in "
                        + "its own launcher profile.", 14f));
        ScrollColumn list = new ScrollColumn(8);
        ButtonGroup g = new ButtonGroup();
        List<RadioRow> rows = new ArrayList<>();
        if (chosen != null && chosen != newGame && !found.contains(chosen)) chosen = null;
        // the games it can host, then the new one, then the ones it cannot (greyed, with why)
        List<Instances.Instance> offer = new ArrayList<>();
        for (Instances.Instance i : found) if (Core.hostable(bd, i)) offer.add(i);
        if (!made) offer.add(newGame());
        for (Instances.Instance i : found) if (!Core.hostable(bd, i)) offer.add(i);
        for (Instances.Instance i : offer) {
            boolean fresh = i == newGame;
            boolean ok = fresh || Core.hostable(bd, i);
            boolean moddy = ok && Json.truthy(Json.mapOrEmpty(Bundle.version(bd, i.mc), "moddy").get("release"));
            String detail = fresh ? "Minecraft " + i.mc + " · NeoForge " + i.neoforge + " · its own profile, \"" + i.name + "\""
                    : i.launcher + " · Minecraft " + i.mc + " · NeoForge " + i.neoforge;
            String why = ok ? null : Core.isSolo(i.gameDir) ? "Your Just Moddy game: it stays as it is."
                    : Core.notOfferedLine(bd, i.mc);
            RadioRow r = new RadioRow(fresh ? "A new game made for you" : i.name, detail, why,
                    ok ? (moddy ? "Full support" : "Friends only, no Moddy") : null, moddy ? OK : MUTED);
            r.setEnabled(ok);
            if (ok && chosen == null) chosen = i;
            r.setSelected(i == chosen);
            r.addActionListener(e -> {
                chosen = i;
                list.repaint();
            });
            g.add(r);
            rows.add(r);
            list.add(r);
        }
        arrowKeys(g, rows);
        b.add(scrollRows(list, rows, 262));
        b.add(b.keepWidth(new Link("My game isn't listed: choose its folder…", 13f, e -> chooseFolder())));
        next.setEnabled(chosen != null);
        for (RadioRow r : rows) if (r.isSelected()) firstFocus.put(HOST_PICK, r);
        if (rows.stream().noneMatch(RadioRow::isSelected)) firstFocus.put(HOST_PICK, next);
    }

    /** Rows in a list that scrolls past {@code max} px, keeping the row with keyboard focus in sight. */
    static javax.swing.JScrollPane scrollRows(ScrollColumn list, List<RadioRow> rows, int max) {
        javax.swing.JScrollPane sp = new javax.swing.JScrollPane(list, javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(null);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.getVerticalScrollBar().setUnitIncrement(20);
        sp.setPreferredSize(new Dimension(520, Math.min(list.heightFor(520), max)));
        for (RadioRow r : rows)
            r.addFocusListener(new java.awt.event.FocusAdapter() {
                @Override
                public void focusGained(java.awt.event.FocusEvent e) {
                    r.scrollRectToVisible(new java.awt.Rectangle(0, 0, r.getWidth(), r.getHeight()));
                }
            });
        return sp;
    }

    void chooseFolder() {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("Choose your game's folder");
        if (fc.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        Instances.Instance i = Instances.identify(fc.getSelectedFile().toPath(), mcdir, ctx.roots);
        if (i == null) {
            JOptionPane.showMessageDialog(frame, "That folder is not a NeoForge game this installer can read. Choose the folder "
                    + "of a NeoForge instance (Prism, CurseForge, the Modrinth App) or a Minecraft Launcher game folder.",
                    "Not a NeoForge game", JOptionPane.WARNING_MESSAGE);
            return;
        }
        List<Instances.Instance> l = new ArrayList<>();
        l.add(i);
        for (Instances.Instance x : found) if (!Files2.samePath(x.gameDir, i.gameDir)) l.add(x);
        found = l;
        chosen = Core.hostable(bundle(), i) ? i : null;
        show(HOST_PICK);
    }

    // ── Host 2: your name and mods ────────────────────────────────────────────────────────────────────────────────

    String moddyVersion;
    final List<String> notes = new ArrayList<>();
    CheckRow moddyBox;
    final Map<String, CheckRow> worldBoxes = new LinkedHashMap<>();
    Timer lookup;
    MarkLine nameStatus;
    Face face;
    Btn installBtn;
    int lookupSeq;

    void hostName(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(HOST_PICK));
        installBtn = new Btn("Install", true, KeyEvent.VK_I, e -> startHost());
        Column b = frame(p, rail(HOST_STEPS, 1, false), null, back, installBtn);
        b.add(h1("Your name and mods"));
        Column nm = new Column(6, new Insets(0, 0, 0, 0));
        Text lbl = label("Your Minecraft Java name");
        nm.add(lbl);
        JTextField field = field(hostNameText, 16f, false);
        field.getAccessibleContext().setAccessibleName("Your Minecraft Java name");
        face = new Face(38);
        face.set(hostFace);
        nameStatus = new MarkLine(Mark.NONE, List.of(plain("")), 13f, MUTED, false, 6);
        Row r = new Row(12);
        r.add(field);
        r.add(face);
        r.add(r.grow(nameStatus));
        nm.add(r);
        nm.add(new Text("Your invitation carries this name, so your friends know it is you.", 12.5f, MUTED, false, 1.5f));
        b.add(nm);

        Column also = new Column(10, new Insets(12, 0, 0, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(LINE);
                g.fillRect(0, 0, getWidth(), 1);
            }
        };
        also.add(label("Also add"));
        notes.clear();
        Feedback note = notes::add;
        moddyVersion = Core.hostModdy(bundle(), chosen.mc, chosen.gameDir.resolve("mods"), true, note);
        moddyBox = new CheckRow("Moddy the Wish Watch" + (moddyVersion != null ? " " + moddyVersion : ""),
                moddyVersion != null ? "Recommended. Wish for creatures, buildings and items, together."
                        : "Not available for Minecraft " + chosen.mc + " yet: friend play works without it.", moddyVersion != null);
        moddyBox.setEnabled(moddyVersion != null);
        moddyBox.addActionListener(e -> worldsFollow());
        also.add(moddyBox);
        worldBoxes.clear();
        for (String w : Invite.WORLDS) {
            CheckRow c = new CheckRow("Moddy Worlds: the " + Character.toUpperCase(w.charAt(0)) + w.substring(1),
                    w.equals("isle") ? "A ready-made world to explore." : "Waves of creatures to fight together.", false);
            worldBoxes.put(w, c);
            also.add(c);
        }
        worldsFollow();
        b.add(also);
        b.push();
        Text always = new Text("Always added: e4all (Open to LAN for your friends), Simple Voice Chat, and AutoModpack (sends "
                + "your friends your other mods).", 12.5f, MUTED, false, 1.5f);
        b.add(always);
        Row legal = new Row(0);
        legal.add(new Text("Read ", 12.5f, MUTED, false, 1.5f));
        legal.add(new Link("our privacy notice", 12.5f, e -> browse("https://www.moddythewishwatch.com/legal#privacy")));
        legal.add(new Text(".", 12.5f, MUTED, false, 1.5f));
        b.add(legal);
        b.gapAbove(legal, 0);

        field.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                changed(field.getText());
            }

            public void removeUpdate(DocumentEvent e) {
                changed(field.getText());
            }

            public void changedUpdate(DocumentEvent e) {
                changed(field.getText());
            }
        });
        showNameState();
        firstFocus.put(HOST_NAME, field);
    }

    /** A world can be ticked only with Moddy ticked, when the bundle pins it, and when this Moddy is new enough. */
    void worldsFollow() {
        for (Map.Entry<String, CheckRow> e : worldBoxes.entrySet()) {
            String w = e.getKey();
            CheckRow c = e.getValue();
            Map<String, Object> rel = Invite.worldRelease(bundle(), chosen.mc, w);
            String need = rel == null || moddyVersion == null ? null : Invite.worldNeedsNewer(bundle(), chosen.mc, w, moddyVersion);
            String why = moddyVersion == null ? "Needs Moddy."
                    : rel == null ? "Not available for Minecraft " + chosen.mc + "."
                    : need != null ? "Needs Moddy " + need + " or newer; this game gets Moddy " + moddyVersion + "." : null;
            boolean can = why == null && moddyBox.isSelected();
            c.setEnabled(can);
            if (!can) c.setSelected(false);
            if (why != null) c.setLine(why, WARN);
            else c.setLine(w.equals("isle") ? "A ready-made world to explore." : "Waves of creatures to fight together.", MUTED);
        }
    }

    /** The name's state: 0 empty, 1 checking, 2 found, 3 no such account, 4 Mojang unreachable, 5 not a name. */
    int nameState;
    String nameProblem = "";

    void changed(String text) {
        hostNameText = text.strip();
        who = null;
        hostFace = null;
        int seq = ++lookupSeq;
        if (hostNameText.isEmpty()) nameState = 0;
        else if (!Invite.NAME_RE.matcher(hostNameText).matches()) nameState = 5;
        else {
            nameState = 1;
            if (lookup != null) lookup.stop();
            lookup = new Timer(450, e -> lookUp(hostNameText, seq));
            lookup.setRepeats(false);
            lookup.start();
        }
        showNameState();
    }

    void lookUp(String name, int seq) {
        new SwingWorker<Object[], Void>() {
            @Override
            protected Object[] doInBackground() {
                try {
                    Map<String, Object> w = Core.hostName(net, name, new moddyfriends.Ask(true, s -> {}, null));
                    return new Object[]{w, Skins.face(net, (String) w.get("uuid"))};
                } catch (Refuse r) {
                    return new Object[]{r};
                }
            }

            @Override
            protected void done() {
                if (seq != lookupSeq) return;
                try {
                    Object[] r = get();
                    if (r[0] instanceof Refuse) {
                        String m = ((Refuse) r[0]).getMessage();
                        nameState = m.contains("could not be reached") ? 4 : 3;
                    } else {
                        who = Json.map(r[0]);
                        hostFace = (BufferedImage) r[1];
                        nameState = 2;
                    }
                } catch (Exception e) {
                    nameState = 4;
                }
                showNameState();
            }
        }.execute();
    }

    /** The live name check's words, by state. */
    static final String[] NAME_WORDS = {"", "Checking…", "Found", "No Java account has this name",
            "Mojang's name check could not be reached", "3 to 16 letters, digits or _"};

    void showNameState() {
        if (nameStatus == null) return;
        String[] words = NAME_WORDS;
        nameStatus.set(nameState == 2 ? Mark.DONE : nameState >= 3 ? Mark.WARN : Mark.NONE, words[nameState]);
        nameStatus.text.setColor(nameState == 2 ? OK : nameState >= 3 ? WARN : MUTED);
        nameStatus.getAccessibleContext().setAccessibleName("Name check: " + words[nameState]);
        face.set(hostFace);
        installBtn.setEnabled(nameState == 2);
        nameStatus.revalidate();
        Container2.repaintUp(nameStatus);
    }

    // ── Host 3: installing ────────────────────────────────────────────────────────────────────────────────────────

    Progress progress;

    void startHost() {
        List<String> worlds = new ArrayList<>();
        for (Map.Entry<String, CheckRow> e : worldBoxes.entrySet()) if (e.getValue().isSelected()) worlds.add(e.getKey());
        try {
            hostPlan = chosen == newGame ? Core.planHostNew(bundle(), chosen.mc, mcdir, moddyBox.isSelected(), worlds, s -> {})
                    : Core.planHost(bundle(), chosen, moddyBox.isSelected(), worlds, s -> {});
            Core.sign(hostPlan, who);
        } catch (Refuse r) {
            JOptionPane.showMessageDialog(frame, r.getMessage(), "Can't host this game", JOptionPane.WARNING_MESSAGE);
            return;
        }
        show(HOST_INSTALL);
        Work w = new Work(progress, () -> Core.installHost(hostPlan, net, progress.feedback(running), ctx), () -> show(HOST_DONE));
        running = w;
        w.execute();
    }

    void hostInstall(JPanel p) {
        Btn cancel = new Btn("Cancel", false, KeyEvent.VK_C, e -> cancelOrBack(HOST_NAME));
        Column b = frame(p, rail(HOST_STEPS, 2, false), null, cancel);
        boolean fresh = hostPlan.newGame != null;
        b.add(h1(fresh ? "Making your new game" : "Adding friend play to " + chosen.name));
        progress = new Progress(cancel);
        if (fresh) {
            progress.task("Minecraft's files", Mark.TODO, "Minecraft " + hostPlan.mc);
            progress.task("The Launcher's Java", Mark.TODO, "The Minecraft Launcher's Java");
            progress.task("NeoForge's installer", Mark.TODO, "NeoForge " + hostPlan.neoforge);
        } else
            progress.task("check", Mark.DONE, "Checked " + chosen.name + ": Minecraft " + chosen.mc + ", NeoForge " + chosen.neoforge);
        for (Core.Spec s : hostPlan.specs) progress.file(s.name, display(hostPlan.bundle, hostPlan.mc, s), shortName(s), s.size);
        progress.task("settings", Mark.TODO, "Set e4all's Online Mode and what AutoModpack sends");
        if (fresh) progress.task("profile", Mark.TODO, "The profile \"" + hostPlan.newGame.name + "\"");
        progress.task("link", Mark.TODO, "Make your invitation link");
        progress.into(b);
        b.add(body(fresh ? "Close the Minecraft Launcher while this runs: it rewrites its profile list. Your own games, worlds "
                + "and mods are not touched." : "Your worlds, settings and other mods are not touched. Only these files are added, "
                + "and Fix my setup can put them back.", 13f));
        firstFocus.put(HOST_INSTALL, cancel);
    }

    void cancelOrBack(String back) {
        if (running != null && !running.isDone()) running.cancelled = true;
        else show(back);
    }

    /** "e4all 2.5.5", "Simple Voice Chat 2.6.22", "Moddy the Wish Watch 1.0.9", "Moddy Worlds: the Isle". */
    static String display(Map<String, Object> b, String mc, Core.Spec s) {
        if (s.key == null) return s.name;
        if (s.key.equals("moddy")) {
            java.util.regex.Matcher m = Core.MODDY_JAR.matcher(s.name);
            return "Moddy the Wish Watch" + (m.matches() ? " " + m.group(1) : "");
        }
        if (s.key.startsWith("worlds-")) {
            String w = s.key.substring(7);
            return "Moddy Worlds: the " + Character.toUpperCase(w.charAt(0)) + w.substring(1);
        }
        Map<String, Object> mod = Json.map(Json.map(b.get("mods")).get(s.key));
        Map<String, Object> pin = Json.map(Json.map(Bundle.version(b, mc).get("mods")).get(s.key));
        String v = pin == null ? "" : String.valueOf(pin.get("version_number"));
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9]+(\\.[0-9]+)+(-rc\\.[0-9]+)?)(-neoforge)?$").matcher(v);
        if (m.find()) v = m.group(1);                       // "neoforge-1.21.8-2.6.22" -> "2.6.22", "2.5.5-neoforge" -> "2.5.5"
        return (mod != null ? mod.get("name") : s.key) + (v.isEmpty() ? "" : " " + v);
    }

    static String shortName(Core.Spec s) {
        if (s.key == null) return s.name;
        if (s.key.equals("moddy")) return "Moddy";
        if (s.key.startsWith("worlds-")) return "Moddy Worlds";
        switch (s.key) {
            case "e4all": return "e4all";
            case "voicechat": return "Simple Voice Chat";
            case "automodpack": return "AutoModpack";
            default: return s.name;
        }
    }

    // ── Host 4: invite friends ────────────────────────────────────────────────────────────────────────────────────

    void hostDone(JPanel p) {
        Btn done = new Btn("Done", true, KeyEvent.VK_D, e -> show(START));
        Column b = frame(p, rail(HOST_STEPS, 3, false), null, done);
        b.add(h1("You're ready to host"));
        b.add(body("Send this link to your friends. It shows them how to set up a game that matches yours.", 14f));
        Row r = new Row(8);
        JTextField link = field(hostPlan.link(), 13f, true);
        link.setEditable(false);
        link.setBackground(RAIL);
        link.getAccessibleContext().setAccessibleName("Invitation link");
        link.setCaretPosition(0);
        Btn copy = new Btn("Copy link", true, KeyEvent.VK_C, null);
        copy.addActionListener(e -> {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(hostPlan.link()), null);
                copy.setText("Copied");
            } catch (Exception x) {
                link.selectAll();
                link.requestFocusInWindow();
            }
            copy.revalidate();
            copy.repaint();
        });
        r.add(r.grow(link));
        r.add(copy);
        b.add(r);
        Column then = new Column(10, new Insets(4, 0, 0, 0));
        then.add(label("Then"));
        Row first = new Row(10);
        first.add(first.grow(numbered(1, List.of(plain("Add each friend to "), bold("Your friends"), plain(" by their Java name.")))));
        first.add(new Link("Open Your friends", 13f, e -> {
            friendsSaid = null;
            show(FRIENDS);
        }));
        then.add(first);
        then.add(numbered(2, hostPlan.newGame != null
                ? List.of(plain("Open the Minecraft Launcher, pick "), bold(hostPlan.newGame.name), plain(", press Play, open a "
                        + "world and choose "), bold("Open to LAN"), plain("."))
                : List.of(plain("Open your launcher, play " + chosen.name + ", open a world and choose "), bold("Open to LAN"),
                        plain("."))));
        then.add(numbered(3, List.of(plain("Send your friends the address e4all puts in the chat. When a friend first joins, "
                + "AutoModpack gives them the rest of your mods and settings."))));
        if (hostPlan.moddy == null && moddyVersion == null)
            then.add(body("Moddy is not in this invitation: " + Core.noModdyLine(chosen.mc), 12.5f));
        b.add(then);
        p.putClientProperty("copy", copy);
        firstFocus.put(HOST_DONE, copy);
    }

    // ── Join 1: paste the link ────────────────────────────────────────────────────────────────────────────────────

    JTextArea pasteArea;

    void joinPaste(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(START));
        Btn next = new Btn("Next", true, KeyEvent.VK_N, e -> checkInvitation(pasteArea.getText()));
        Column b = frame(p, rail(JOIN_STEPS, 0, false), null, back, next);
        b.add(h1("Join a friend's game"));
        b.add(body("Paste the invite your friend sent you. If it is already copied, it is filled in for you.", 14f));
        b.add(label("Invitation link"));
        pasteArea = area(pasted);
        pasteArea.getAccessibleContext().setAccessibleName("Invitation link");
        // Enter in the box presses Next (a link has no line breaks)
        pasteArea.getInputMap().put(javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "moddy-next");
        pasteArea.getActionMap().put("moddy-next", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                next.doClick();
            }
        });
        javax.swing.JScrollPane box = scrolled(pasteArea, 6);
        b.add(box);
        b.gapAbove(box, 6);
        firstFocus.put(JOIN_PASTE, pasteArea);
    }

    void checkInvitation(String text) {
        pasted = text == null ? "" : text.strip();
        try {
            Invite.decode(pasted);
        } catch (Refuse.BadInvite e) {
            badLink = explain(e.getMessage());
            show(JOIN_BAD);
            return;
        }
        Work w = new Work(null, () -> {
            joinPlan = Core.planJoin(pasted, mcdir, net, ctx);
            joinFace = Skins.face(net, joinPlan.inv.hostUuid);
        }, () -> show(JOIN_CHECK));
        w.onRefuse = m -> {
            badLink = explain(m.replaceFirst("^invitation refused: ", ""));
            show(JOIN_BAD);
        };
        running = w;
        w.execute();
    }

    /** A refusal in a player's words: {title, what to do}. */
    static String[] explain(String m) {
        if (m.contains("cut short") || m.contains("does not decode") || m.contains("characters an invitation never has")
                || m.contains("no invitation code"))
            return new String[]{m.contains("no invitation code") ? "There is no link here yet" : "This link is cut off",
                    "Part of the invitation is missing, so it can't be read. Copy the whole link from your friend's message and "
                            + "paste it again, or ask them to send it again."};
        if (m.contains("needs a newer installer"))
            return new String[]{"This invitation needs a newer installer",
                    "Your friend's installer is newer than this one. Download this installer again from the invitation's page."};
        if (m.contains("is not supported"))
            return new String[]{"This Minecraft version can't be used for friend play", m};
        if (m.contains("not published"))
            return new String[]{"This invitation needs a newer installer", m};
        return new String[]{"This invitation can't be used", m};
    }

    // ── Join 2: check it ──────────────────────────────────────────────────────────────────────────────────────────

    void joinCheck(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(JOIN_PASTE));
        Btn go = new Btn("Set up my game", true, KeyEvent.VK_S, e -> startJoin());
        Column b = frame(p, rail(JOIN_STEPS, 1, false), null, back, go);
        b.add(h1("Check the invitation"));
        Invite.Invitation inv = joinPlan.inv;
        Row who = new Row(14);
        Face f = new Face(48);
        f.set(joinFace);
        who.add(f);
        Column c = new Column(2, new Insets(0, 0, 0, 0));
        c.add(new Text(List.of(bold(inv.hostName), plain(" invited you to play")), 17f, INK, false, 1.35f));
        c.add(new Text("Minecraft " + inv.mc + " · NeoForge " + inv.neo, 13f, MUTED, false, 1.4f));
        who.add(who.grow(c));
        b.add(who);
        Column items = new Column(7, new Insets(0, 0, 0, 0));
        for (Core.Spec s : joinPlan.specs) {
            String d = display(joinPlan.bundle, inv.mc, s);
            String what = "e4all".equals(s.key) ? ": joins " + inv.hostName + "'s game"
                    : "voicechat".equals(s.key) ? ": talk while you play"
                    : "automodpack".equals(s.key) ? ": brings " + inv.hostName + "'s other mods" : "";
            items.add(new MarkLine(Mark.DONE, d + what, 14f));
        }
        b.add(items);
        if (inv.moddy == null)
            b.add(body(Json.truthy(Json.mapOrEmpty(Bundle.version(joinPlan.bundle, inv.mc), "moddy").get("release"))
                    ? inv.hostName + " plays without Moddy, so this install has none." : Core.noModdyLine(inv.mc), 12.5f));
        Box note = new Box(TINT, null, new Insets(12, 14, 12, 14), 0);
        List<Run> runs = new ArrayList<>(List.of(plain("This makes a new profile, "), bold(joinPlan.target.name),
                plain(", in your Minecraft Launcher. " + inv.hostName + "'s other mods arrive only in it: your own games, "
                        + "worlds and mods stay as they are. ")));
        runs.add(plain(joinPlan.prev != null ? "It is already set up: this checks it and puts back anything missing."
                : "First time: about " + estimateMb() + " MB to download."));
        note.add(new Text(runs, 13.5f, INK, false, 1.5f));
        b.add(note);
        firstFocus.put(JOIN_CHECK, go);
    }

    /** A first join's download, before anything is fetched: the mods' pinned sizes, plus what this .minecraft lacks. */
    long estimateMb() {
        long bytes = 0;
        for (Core.Spec s : joinPlan.specs) bytes += s.size == null ? 0 : s.size;
        Invite.Invitation inv = joinPlan.inv;
        if (Game.neoforgeInstalled(mcdir, inv.neo) == null) bytes += 150L << 20;           // NeoForge and its libraries
        if (!Files.isRegularFile(mcdir.resolve("versions").resolve(inv.mc).resolve(inv.mc + ".jar"))) bytes += 30L << 20;
        String comp = Game.javaMajorDefault(inv.mc) >= 25 ? "java-runtime-epsilon" : "java-runtime-delta";
        if (Game.javaExe(mcdir, comp, ctx.plat) == null) bytes += 200L << 20;              // the Launcher's Java
        return Math.max(1, Math.round(bytes / 1048576.0 / 10) * 10);
    }

    // ── Join: setting up ──────────────────────────────────────────────────────────────────────────────────────────

    void startJoin() {
        show(JOIN_INSTALL);
        Work w = new Work(progress, () -> Core.installJoin(joinPlan, net, progress.feedback(running), ctx), () -> show(JOIN_DONE));
        running = w;
        w.execute();
    }

    void joinInstall(JPanel p) {
        Btn cancel = new Btn("Cancel", false, KeyEvent.VK_C, e -> cancelOrBack(JOIN_CHECK));
        Column b = frame(p, rail(JOIN_STEPS, 2, false), null, cancel);
        Invite.Invitation inv = joinPlan.inv;
        b.add(h1("Setting up " + joinPlan.target.name));
        progress = new Progress(cancel);
        progress.task("Minecraft's files", Mark.TODO, "Minecraft " + inv.mc);
        progress.task("The Launcher's Java", Mark.TODO, "The Minecraft Launcher's Java");
        progress.task("NeoForge's installer", Mark.TODO, "NeoForge " + inv.neo);
        for (Core.Spec s : joinPlan.specs) progress.file(s.name, display(joinPlan.bundle, inv.mc, s), shortName(s), s.size);
        progress.task("profile", Mark.TODO, "The profile \"" + joinPlan.target.name + "\"");
        progress.into(b);
        b.add(body("Close the Minecraft Launcher while this runs: it rewrites its profile list. Your own worlds and mods are not touched.", 13f));
        firstFocus.put(JOIN_INSTALL, cancel);
    }

    // ── Join 3: all set ───────────────────────────────────────────────────────────────────────────────────────────

    void joinDone(JPanel p) {
        Btn done = new Btn("Done", true, KeyEvent.VK_D, e -> show(START));
        Column b = frame(p, rail(JOIN_STEPS, 2, true), null, done);
        b.add(h1("All set"));
        String hn = joinPlan.inv.hostName;
        Column steps = new Column(10, new Insets(0, 0, 0, 0));
        steps.add(numbered(1, List.of(plain("Open the Minecraft Launcher, pick "), bold(joinPlan.target.name),
                plain(" and press Play. Sign in if it asks."))));
        steps.add(numbered(2, List.of(plain("Ask " + hn + " to add your Java name to their friends list, and for the address "
                + "of their game."))));
        steps.add(numbered(3, List.of(plain("Choose Multiplayer, then Direct Connection, and paste the address. The first time, "
                + "AutoModpack fetches " + hn + "'s other mods and settings and restarts the game once."))));
        b.add(steps);
        b.push();
        b.add(body("Is the player's Microsoft account in a family group? A guardian needs to allow multiplayer once, in "
                + "Microsoft Family settings.", 12.5f));
        Link how = b.keepWidth(new Link("How?", 12.5f, e -> browse("https://www.moddythewishwatch.com/friends")));
        b.add(how);
        b.gapAbove(how, 2);
        firstFocus.put(JOIN_DONE, done);
    }

    // ── Join: a broken link ───────────────────────────────────────────────────────────────────────────────────────

    void joinBad(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(START));
        Btn again = new Btn("Paste again", true, KeyEvent.VK_P, e -> {
            pasted = "";
            show(JOIN_PASTE);
        });
        Column b = frame(p, rail(JOIN_STEPS, 0, false), null, back, again);
        b.add(h1("Join a friend's game"));
        Column t = new Column(4, new Insets(0, 0, 0, 0));
        t.add(new Text(badLink[0], 14.5f, WARN, true, 1.4f));
        t.add(new Text(badLink[1], 13.5f, INK, false, 1.5f));
        b.add(markBox(Mark.WARN, WARN_TINT, null, t));
        firstFocus.put(JOIN_BAD, again);
    }

    // ── Just Moddy (#22): choose a version, setting up, all set ──────────────────────────────────────────────────

    /** The version chosen on Just Moddy's first screen; null: the bundle's default. */
    String soloMc;
    Core.SoloPlan soloPlan;

    void soloPick(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(START));
        Btn install = new Btn("Install", true, KeyEvent.VK_I, e -> startSolo());
        Column b = frame(p, rail(SOLO_STEPS, 0, false), null, back, install);
        b.add(h1("Just install Moddy"));
        b.add(body("Moddy the Wish Watch on its own, for playing by yourself: NeoForge and Moddy in a new launcher profile, "
                + "with no multiplayer mods.", 14f));
        Map<String, Object> bd = bundle();
        List<String> order = Core.soloOrder(bd);
        if (soloMc == null || !order.contains(soloMc)) soloMc = Bundle.soloDefault(bd);
        b.add(label("Minecraft version"));
        ScrollColumn list = new ScrollColumn(8);
        ButtonGroup g = new ButtonGroup();
        List<RadioRow> rows = new ArrayList<>();
        for (String v : order) {
            Map<String, Object> e = Bundle.soloVersions(bd).get(v);
            boolean both = Bundle.friendsSupports(bd, v);
            RadioRow r = new RadioRow("Minecraft " + v, "NeoForge " + e.get("neoforge") + " · Moddy "
                    + Json.map(e.get("moddy")).get("version"), null, both ? "Also Play with friends" : null, OK);
            r.setSelected(v.equals(soloMc));
            r.addActionListener(x -> {
                soloMc = v;
                list.repaint();
            });
            g.add(r);
            rows.add(r);
            list.add(r);
        }
        arrowKeys(g, rows);
        javax.swing.JScrollPane sp = scrollRows(list, rows, 192);
        b.add(sp);
        b.gapAbove(sp, 6);
        b.push();
        Box note = new Box(TINT, null, new Insets(12, 14, 12, 14), 0);
        note.add(new Text(List.of(plain("This makes a new profile, "), bold(Core.SOLO_NAME), plain(", in your Minecraft Launcher. "
                + "Your own games, worlds and mods stay as they are.")), 13.5f, INK, false, 1.5f));
        b.add(note);
        install.setEnabled(soloMc != null);
        for (RadioRow r : rows) if (r.isSelected()) firstFocus.put(SOLO_PICK, r);
    }

    void startSolo() {
        try {
            soloPlan = Core.planSolo(bundle(), soloMc, mcdir);
        } catch (Refuse r) {
            JOptionPane.showMessageDialog(frame, r.getMessage(), "Can't set up Moddy here", JOptionPane.WARNING_MESSAGE);
            return;
        }
        show(SOLO_INSTALL);
        Work w = new Work(progress, () -> Core.installSolo(soloPlan, net, progress.feedback(running), ctx), () -> show(SOLO_DONE));
        running = w;
        w.execute();
    }

    void soloInstall(JPanel p) {
        Btn cancel = new Btn("Cancel", false, KeyEvent.VK_C, e -> cancelOrBack(SOLO_PICK));
        Column b = frame(p, rail(SOLO_STEPS, 1, false), null, cancel);
        b.add(h1("Setting up Moddy"));
        progress = new Progress(cancel);
        progress.task("Minecraft's files", Mark.TODO, "Minecraft " + soloPlan.mc);
        progress.task("The Launcher's Java", Mark.TODO, "The Minecraft Launcher's Java");
        progress.task("NeoForge's installer", Mark.TODO, "NeoForge " + soloPlan.neoforge());
        for (Core.Spec s : soloPlan.specs) progress.file(s.name, display(soloPlan.bundle, soloPlan.mc, s), shortName(s), s.size);
        progress.task("profile", Mark.TODO, "The profile \"" + soloPlan.target.name + "\"");
        progress.into(b);
        b.add(body("Close the Minecraft Launcher while this runs: it rewrites its profile list. Your own worlds and mods are not "
                + "touched.", 13f));
        firstFocus.put(SOLO_INSTALL, cancel);
    }

    void soloDone(JPanel p) {
        Btn done = new Btn("Done", true, KeyEvent.VK_D, e -> show(START));
        Column b = frame(p, rail(SOLO_STEPS, 2, true), null, done);
        b.add(h1("All set"));
        Column steps = new Column(10, new Insets(0, 0, 0, 0));
        steps.add(numbered(1, List.of(plain("Open the Minecraft Launcher, pick "), bold(soloPlan.target.name),
                plain(" and press Play. Sign in if it asks."))));
        steps.add(numbered(2, List.of(plain("Open a world, or make a new one: Moddy the Wish Watch is part of the game."))));
        b.add(steps);
        b.push();
        b.add(body("To play with friends later, open this installer again and choose Let friends join my game: the profile "
                + "\"" + soloPlan.target.name + "\" stays as it is.", 12.5f));
        firstFocus.put(SOLO_DONE, done);
    }

    // ── Fix my setup ──────────────────────────────────────────────────────────────────────────────────────────────

    /** One install this installer made: its folder, its state, and how the list names it. */
    public static final class Install {
        final Path dir;
        final String name, detail;
        /** Non-null: why it cannot be fixed (a beta-only Minecraft version, F24); it can still be removed. */
        String why;

        Install(Path dir, String name, String detail) {
            this.dir = dir;
            this.name = name;
            this.detail = detail;
        }
    }

    List<Install> installs;
    Install fixChosen;
    Column fixResult;
    String fixOutcome;

    List<Install> installs() {
        List<Install> out = new ArrayList<>();
        for (Path d : Core.installs(mcdir, ctx.roots)) {
            Map<String, Object> st;
            try {
                st = State.read(d);
            } catch (Refuse r) {
                out.add(new Install(d, d.getFileName().toString(), "A record this installer cannot read: " + r.getMessage()));
                continue;
            }
            String host = String.valueOf(Json.mapOrEmpty(st, "host").get("name"));
            String why = Core.unrepairable(bundleOrNull(), st);
            if ("guest".equals(st.get("role")))
                out.add(new Install(d, "Play with " + host, "Minecraft Launcher · " + st.get("mc") + " · joined " + host));
            else {
                Instances.Instance i = Instances.identify(d, mcdir, ctx.roots);
                out.add(new Install(d, i != null ? i.name : d.getFileName().toString(),
                        (i != null ? i.launcher : "Minecraft") + " · " + st.get("mc") + " · you host"));
            }
            out.get(out.size() - 1).why = why;
        }
        return out;
    }

    void fix(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> {
            fixOutcome = null;
            show(START);
        });
        Btn go = new Btn(fixOutcome != null ? "Done" : "Check and fix", true, KeyEvent.VK_K, null);
        Link remove = new Link("Remove friend play from this game…", 13f, e -> uninstallChosen());
        Column b = frame(p, null, remove, fixOutcome != null ? null : back, go);
        b.add(h1("Fix my setup"));
        if (installs == null) installs = installs();
        if (installs.isEmpty()) {
            b.add(body("Nothing set up by this installer was found on this computer. Host a game or join a friend first.", 14f));
            remove.setEnabled(false);
            remove.setVisible(false);
            go.setText("Done");
            go.addActionListener(e -> show(START));
            firstFocus.put(FIX, go);
            return;
        }
        b.add(body("Games with friend play on this computer:", 14f));
        Column list = new Column(8, new Insets(0, 0, 0, 0));
        ButtonGroup g = new ButtonGroup();
        List<RadioRow> rows = new ArrayList<>();
        if (fixChosen == null || !installs.contains(fixChosen)) {
            fixChosen = installs.get(0);
            for (Install i : installs)
                if (i.why == null) {
                    fixChosen = i;
                    break;
                }
        }
        for (Install i : installs) {
            RadioRow r = new RadioRow(i.name, i.detail, i.why, null, MUTED);
            r.dim = i.why != null;           // greyed, and Check and fix is off for it; it can still be removed
            r.setSelected(i == fixChosen);
            r.addActionListener(e -> {
                fixChosen = i;
                fixOutcome = null;
                show(FIX);
            });
            g.add(r);
            rows.add(r);
            list.add(r);
        }
        arrowKeys(g, rows);
        b.add(list);
        if (fixOutcome != null) b.add(markBox(Mark.DONE, null, LINE, new Text(fixRuns(fixOutcome), 13.5f, INK, false, 1.5f)));
        if (fixOutcome == null && fixChosen.why != null) go.setEnabled(false);
        go.addActionListener(e -> {
            if (fixOutcome != null) {
                fixOutcome = null;
                show(START);
            } else repairChosen();
        });
        for (RadioRow r : rows) if (r.isSelected()) firstFocus.put(FIX, fixOutcome != null ? go : r);
    }

    /** The result line: "Checked 3 files in X. **Y was missing and is back.** Nothing else was changed." */
    static List<Run> fixRuns(String outcome) {
        String[] parts = outcome.split("\u0000", -1);
        List<Run> r = new ArrayList<>();
        r.add(plain(parts[0]));
        if (parts.length > 1 && !parts[1].isEmpty()) r.add(bold(" " + parts[1]));
        if (parts.length > 2) r.add(plain(" " + parts[2]));
        return r;
    }

    void repairChosen() {
        Install i = fixChosen;
        if (i == null || i.why != null) return;
        Work w = new Work(null, () -> {
            Map<String, Object> st = State.read(i.dir);
            List<Core.Spec> missing = Core.missing(i.dir, st);
            int n = Json.list(st.get("files")).size();
            Core.repairDir(i.dir, st, net, s -> {}, ctx.cache);
            List<String> names = new ArrayList<>();
            for (Core.Spec s : missing) names.add(s.name);
            fixOutcome = "Checked " + n + " file" + (n == 1 ? "" : "s") + " in " + i.name + ".\u0000"
                    + (missing.isEmpty() ? "Everything is in place." : String.join(", ", names) + (missing.size() == 1 ? " was" : " were")
                    + " missing or changed and " + (missing.size() == 1 ? "is" : "are") + " back.")
                    + "\u0000Nothing else was changed.";
        }, () -> show(FIX));
        w.onRefuse = m -> JOptionPane.showMessageDialog(frame, m, "Fix my setup", JOptionPane.WARNING_MESSAGE);
        running = w;
        w.execute();
    }

    void uninstallChosen() {
        Install i = fixChosen;
        if (i == null) return;
        Map<String, Object> st;
        try {
            st = State.read(i.dir);
        } catch (Refuse r) {
            JOptionPane.showMessageDialog(frame, r.getMessage(), "Remove friend play", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String plan = String.join("\n", Core.uninstallPlan(i.dir, st));
        int ok = JOptionPane.showConfirmDialog(frame, "Remove friend play from " + i.name + "?\n\n" + plan,
                "Remove friend play", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        List<String> said = new ArrayList<>();
        Work w = new Work(null, () -> Core.uninstallDir(i.dir, st, said::add), () -> {
            installs = null;
            fixOutcome = null;
            show(FIX);
            JOptionPane.showMessageDialog(frame, "Friend play is removed from " + i.name + ".\n" + String.join("\n", said),
                    "Remove friend play", JOptionPane.INFORMATION_MESSAGE);
        });
        w.onRefuse = m -> JOptionPane.showMessageDialog(frame, m, "Remove friend play", JOptionPane.WARNING_MESSAGE);
        running = w;
        w.execute();
    }

    // ── Your friends ──────────────────────────────────────────────────────────────────────────────────────────────

    /** What Add or Remove last said: {"done" or "warn", the words}; null: nothing yet. */
    String[] friendsSaid;
    String friendText = "";
    Map<String, Object> friendWho;
    BufferedImage friendFace;
    /** The typed name's state, as {@link #nameState}: 0 empty, 1 checking, 2 found, 3 no such account, 4 unreachable, 5 not a name. */
    int friendState;
    int friendSeq;
    Timer friendLookup;
    MarkLine friendStatus;
    Face friendFaceBox;
    Btn addBtn, removeBtn;
    /** The chosen row's account id. */
    String friendChosen;
    /** Faces fetched so far (account id -> face), and each row's face, filled in when its face arrives. */
    final Map<String, BufferedImage> faces = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<String, Face> faceBoxes = new LinkedHashMap<>();
    final java.util.Set<String> facesAsked = java.util.concurrent.ConcurrentHashMap.newKeySet();

    Path friendsPath() {
        return friendsFile != null ? friendsFile : FriendList.defaultPath();
    }

    void friends(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(START));
        removeBtn = new Btn("Remove", false, KeyEvent.VK_R, e -> removeFriend());
        addBtn = new Btn("Add", true, KeyEvent.VK_A, e -> addFriend());
        Column b = frame(p, null, null, back, removeBtn);
        // Add, beside the name, is this screen's primary button and its default (Enter adds the name just typed)
        p.putClientProperty("default", addBtn);
        if (frame != null) SwingUtilities.invokeLater(() -> frame.getRootPane().setDefaultButton(addBtn));
        b.add(h1("Your friends"));
        b.add(body("Only the friends on this list can join the games you host. Add each one by their Minecraft Java name.", 14f));
        Map<String, Object> doc = null;
        String bad = null;
        try {
            doc = FriendList.read(friendsPath());
        } catch (Refuse r) {
            bad = r.getMessage();
        }
        Column nm = new Column(6, new Insets(0, 0, 0, 0));
        nm.add(label("A friend's Minecraft Java name"));
        JTextField field = field(friendText, 16f, false);
        field.getAccessibleContext().setAccessibleName("A friend's Minecraft Java name");
        friendFaceBox = new Face(38);
        friendStatus = new MarkLine(Mark.NONE, List.of(plain("")), 13f, MUTED, false, 6);
        Row r = new Row(12);
        r.add(field);
        r.add(friendFaceBox);
        r.add(r.grow(friendStatus));
        r.add(addBtn);
        nm.add(r);
        b.add(nm);
        if (friendsSaid != null)
            b.add(new MarkLine("done".equals(friendsSaid[0]) ? Mark.DONE : Mark.WARN, List.of(plain(friendsSaid[1])), 13.5f,
                    "done".equals(friendsSaid[0]) ? OK : WARN, false, 8));
        faceBoxes.clear();
        List<Map<String, Object>> fl = doc == null ? List.of() : FriendList.ordered(doc);
        if (bad != null) {
            Column t = new Column(4, new Insets(0, 0, 0, 0));
            t.add(new Text("Your friends list can't be read", 14.5f, WARN, true, 1.4f));
            t.add(new Text(bad, 13f, INK, false, 1.5f));
            b.add(markBox(Mark.WARN, WARN_TINT, null, t));
            field.setEnabled(false);
        } else if (fl.isEmpty()) {
            Box none = new Box(TINT, null, new Insets(12, 14, 12, 14), 0);
            none.add(new Text("No friends yet. Type a friend's Java name above and press Add: they can then join any game you "
                    + "host.", 13.5f, INK, false, 1.5f));
            b.add(none);
        } else {
            b.add(label(fl.size() == 1 ? "1 friend" : fl.size() + " friends"));
            ScrollColumn list = new ScrollColumn(8);
            ButtonGroup g = new ButtonGroup();
            List<RadioRow> rows = new ArrayList<>();
            if (friendChosen != null && fl.stream().noneMatch(f -> friendChosen.equals(f.get("uuid")))) friendChosen = null;
            for (Map<String, Object> f : fl) {
                String u = (String) f.get("uuid"), added = String.valueOf(f.get("added"));
                RadioRow row = new RadioRow((String) f.get("name"), "On your list since " + (added.length() >= 10 ? added.substring(0, 10)
                        : added), null, null, MUTED);
                faceBoxes.put(u, row.face(faces.get(u)));
                row.setSelected(u.equals(friendChosen));
                row.addActionListener(e -> {
                    friendChosen = u;
                    removeBtn.setEnabled(true);
                    list.repaint();
                });
                g.add(row);
                rows.add(row);
                list.add(row);
            }
            arrowKeys(g, rows);
            javax.swing.JScrollPane sp = new javax.swing.JScrollPane(list, javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                    javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            sp.setBorder(null);
            sp.setOpaque(false);
            sp.getViewport().setOpaque(false);
            sp.getVerticalScrollBar().setUnitIncrement(20);
            int rowH = rows.get(0).heightFor(600);
            sp.setPreferredSize(new Dimension(600, Math.min(rows.size(), 3) * (rowH + 8) - 6));
            b.add(sp);
            b.gapAbove(sp, 6);
            fetchFaces(fl);
        }
        removeBtn.setEnabled(friendChosen != null);
        field.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                friendChanged(field.getText());
            }

            public void removeUpdate(DocumentEvent e) {
                friendChanged(field.getText());
            }

            public void changedUpdate(DocumentEvent e) {
                friendChanged(field.getText());
            }
        });
        showFriendState();
        firstFocus.put(FRIENDS, field);
    }

    /** A column that scrolls: as wide as its viewport, as tall as its rows. */
    static final class ScrollColumn extends Column implements javax.swing.Scrollable {
        ScrollColumn(int gap) {
            super(gap, new Insets(1, 1, 1, 1));
        }

        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        public int getScrollableUnitIncrement(java.awt.Rectangle r, int orientation, int direction) {
            return 20;
        }

        public int getScrollableBlockIncrement(java.awt.Rectangle r, int orientation, int direction) {
            return Math.max(20, r.height - 20);
        }

        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    /** Each friend's face, off the event thread, once per window. */
    void fetchFaces(List<Map<String, Object>> fl) {
        List<String> want = new ArrayList<>();
        for (Map<String, Object> f : fl) if (facesAsked.add((String) f.get("uuid"))) want.add((String) f.get("uuid"));
        if (want.isEmpty()) return;
        new SwingWorker<Void, String>() {
            @Override
            protected Void doInBackground() {
                for (String u : want) {
                    BufferedImage i = Skins.face(net, u);
                    if (i != null) {
                        faces.put(u, i);
                        publish(u);
                    }
                }
                return null;
            }

            @Override
            protected void process(List<String> got) {
                for (String u : got) {
                    Face f = faceBoxes.get(u);
                    if (f != null) f.set(faces.get(u));
                }
            }
        }.execute();
    }

    void friendChanged(String text) {
        friendText = text.strip();
        friendWho = null;
        friendFace = null;
        int seq = ++friendSeq;
        if (friendText.isEmpty()) friendState = 0;
        else if (!Invite.NAME_RE.matcher(friendText).matches()) friendState = 5;
        else {
            friendState = 1;
            if (friendLookup != null) friendLookup.stop();
            friendLookup = new Timer(450, e -> friendLookUp(friendText, seq));
            friendLookup.setRepeats(false);
            friendLookup.start();
        }
        showFriendState();
    }

    void friendLookUp(String name, int seq) {
        new SwingWorker<Object[], Void>() {
            @Override
            protected Object[] doInBackground() {
                try {
                    Map<String, Object> w = Core.javaAccount(net, name, "their");
                    return new Object[]{w, Skins.face(net, (String) w.get("uuid"))};
                } catch (Refuse r) {
                    return new Object[]{r};
                }
            }

            @Override
            protected void done() {
                if (seq != friendSeq) return;
                try {
                    Object[] r = get();
                    if (r[0] instanceof Refuse) friendState = ((Refuse) r[0]).getMessage().contains("could not be reached") ? 4 : 3;
                    else {
                        friendWho = Json.map(r[0]);
                        friendFace = (BufferedImage) r[1];
                        friendState = 2;
                    }
                } catch (Exception e) {
                    friendState = 4;
                }
                showFriendState();
            }
        }.execute();
    }

    void showFriendState() {
        if (friendStatus == null) return;
        friendStatus.set(friendState == 2 ? Mark.DONE : friendState >= 3 ? Mark.WARN : Mark.NONE, NAME_WORDS[friendState]);
        friendStatus.text.setColor(friendState == 2 ? OK : friendState >= 3 ? WARN : MUTED);
        friendStatus.getAccessibleContext().setAccessibleName("Name check: " + NAME_WORDS[friendState]);
        friendFaceBox.set(friendFace);
        addBtn.setEnabled(friendState == 2);
        friendStatus.revalidate();
        Container2.repaintUp(friendStatus);
    }

    void addFriend() {
        if (friendState != 2 || friendWho == null) return;
        String n = (String) friendWho.get("name"), u = (String) friendWho.get("uuid");
        try {
            friendsSaid = new String[]{"done", Core.addedLine(FriendList.add(friendsPath(), u, n, null), n)};
            if (friendFace != null) {
                faces.put(u, friendFace);
                facesAsked.add(u);
            }
            friendText = "";
            friendWho = null;
            friendFace = null;
            friendState = 0;
            friendChosen = u;
        } catch (Refuse r) {
            friendsSaid = new String[]{"warn", r.getMessage()};
        }
        show(FRIENDS);
    }

    void removeFriend() {
        if (friendChosen == null) return;
        try {
            Map<String, Object> e = FriendList.remove(friendsPath(), friendChosen);
            friendsSaid = e == null ? new String[]{"warn", "That friend is no longer on your list."}
                    : new String[]{"done", Core.removedLine(e)};
        } catch (Refuse r) {
            friendsSaid = new String[]{"warn", r.getMessage()};
        }
        friendChosen = null;
        show(FRIENDS);
    }

    // ── progress and work ─────────────────────────────────────────────────────────────────────────────────────────

    /** The installing screens' bar, its line, and the task list, fed from the core's Feedback on the event thread. */
    public final class Progress {
        final Bar bar = new Bar();
        final Text line = new Text("Starting…", 12.5f, MUTED, false, 1.4f);
        final Map<String, MarkLine> tasks = new LinkedHashMap<>();
        final Map<String, String[]> files = new LinkedHashMap<>();        // name -> {display, short}
        final Map<String, Long> sizes = new LinkedHashMap<>(), got = new LinkedHashMap<>();
        final Btn cancel;
        Column error;
        Column host;

        Progress(Btn cancel) {
            this.cancel = cancel;
        }

        void task(String key, Mark m, String text) {
            tasks.put(key, new MarkLine(m, text, 14f));
        }

        void file(String name, String display, String shortName, Long size) {
            files.put(name, new String[]{display, shortName});
            sizes.put(name, size == null ? 0 : size);
            task(name, Mark.TODO, display);
        }

        void into(Column b) {
            host = b;
            Column c = new Column(6, new Insets(0, 0, 0, 0));
            c.add(bar);
            c.add(line);
            b.add(c);
            Column list = new Column(tasks.size() > 9 ? 4 : 10, new Insets(0, 0, 0, 0));   // a long list packs closer
            for (MarkLine m : tasks.values()) list.add(m);
            b.add(list);
        }

        /** Marks every task before {@code key} done and {@code key} current. */
        void reach(String key) {
            boolean before = true;
            for (Map.Entry<String, MarkLine> e : tasks.entrySet()) {
                if (e.getKey().equals(key)) before = false;
                MarkLine m = e.getValue();
                if (before && m.mark != Mark.DONE) done(e.getKey());
                else if (e.getKey().equals(key) && m.mark == Mark.TODO) {
                    String[] f = files.get(key);
                    m.set(Mark.CURRENT, f != null ? f[0] : m.text.plainText());
                }
            }
        }

        void done(String key) {
            MarkLine m = tasks.get(key);
            if (m == null || m.mark == Mark.WARN) return;
            String[] f = files.get(key);
            m.set(Mark.DONE, f != null ? f[0] + " downloaded and verified" : m.text.plainText());
        }

        /** What a running job says, applied on the event thread. */
        public void progress(String label, long done, long total) {
            if (files.containsKey(label)) {
                reach(label);
                got.put(label, done);
                long all = 0, have = 0;
                for (Map.Entry<String, Long> e : sizes.entrySet()) {
                    all += e.getValue();
                    have += tasks.get(e.getKey()).mark == Mark.DONE ? e.getValue() : got.getOrDefault(e.getKey(), 0L);
                }
                bar.set(all == 0 ? 0 : (double) have / all, false);
                line.set("Downloading " + files.get(label)[1] + ": " + mb(done) + " of " + mb(total) + " MB");
            } else if (tasks.containsKey(label)) {
                reach(label);
                bar.set(total > 0 ? (double) done / total : 0, total <= 0);
                line.set(total > 0 ? label + ": " + done + " of " + total + " files" : label + ": working…");
            }
        }

        public void fileDone(String name) {
            done(name);
            got.put(name, sizes.getOrDefault(name, 0L));
            progress(name, sizes.getOrDefault(name, 0L), sizes.getOrDefault(name, 0L));
            done(name);
        }

        /** Every task done (the job finished). */
        void finish() {
            for (String k : tasks.keySet()) done(k);
            bar.set(1, false);
            line.set("Done");
        }

        void failed(String msg) {
            bar.stop();
            line.setVisible(false);
            bar.setVisible(false);
            Column t = new Column(4, new Insets(0, 0, 0, 0));
            t.add(new Text("Nothing more was changed", 14.5f, WARN, true, 1.4f));
            t.add(new Text(msg, 13.5f, INK, false, 1.5f));
            Box box = markBox(Mark.WARN, WARN_TINT, null, t);
            host.add(box, 1);
            cancel.setText("Back");
            host.revalidate();
            host.repaint();
        }

        /** The core's Feedback for {@code w}: every event hops to the event thread; Cancel is read on the worker's. */
        Feedback feedback(Work w) {
            return new Feedback() {
                public void log(String s) {}

                public void progress(String label, long done, long total) {
                    SwingUtilities.invokeLater(() -> Progress.this.progress(label, done, total));
                }

                public void fileDone(String name) {
                    SwingUtilities.invokeLater(() -> Progress.this.fileDone(name));
                }

                public void checkCancel() {
                    if (w != null && w.cancelled) throw new Refuse.Cancelled();
                }
            };
        }
    }

    static String mb(long bytes) {
        return String.valueOf(Math.round(bytes / 1048576.0));
    }

    interface Job {
        void run() throws Exception;
    }

    /** A job off the event thread; a refusal shows on the progress screen (or {@link #onRefuse}), never as a crash. */
    final class Work extends SwingWorker<Void, Void> {
        final Progress prog;
        final Job job;
        final Runnable then;
        volatile boolean cancelled;
        Consumer<String> onRefuse;

        Work(Progress prog, Job job, Runnable then) {
            this.prog = prog;
            this.job = job;
            this.then = then;
            if (net instanceof HttpNet) ((HttpNet) net).cancelWith(() -> cancelled);
        }

        @Override
        protected Void doInBackground() throws Exception {
            job.run();
            return null;
        }

        @Override
        protected void done() {
            try {
                get();
                if (prog != null) prog.finish();
                then.run();
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable c = e.getCause();
                String m = c instanceof Refuse.Cancelled ? "You pressed Cancel. Files already checked are kept for next time."
                        : c instanceof Refuse || c instanceof IOException ? c.getMessage()
                        : "Something went wrong: " + c;
                if (onRefuse != null) onRefuse.accept(m);
                else if (prog != null) prog.failed(m);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Small helpers for the screen code. */
    static final class Container2 {
        static void repaintUp(Component c) {
            for (Component p = c; p != null; p = p.getParent()) {
                p.invalidate();
                if (p instanceof JPanel && p.getParent() == null) break;
            }
            Component top = SwingUtilities.getRoot(c);
            if (top != null) {
                top.validate();
                top.repaint();
            }
        }
    }
}
