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
import moddyfriends.Json;
import moddyfriends.Modrinth;
import moddyfriends.Net;
import moddyfriends.Refuse;
import moddyfriends.Skins;
import moddyfriends.State;

import static moddyfriends.ui.Ui.*;

/**
 * The windowed installer: one window, a CardLayout of the approved design's screens (Start; Host: choose your game,
 * name and mods, installing, invite friends; Join: paste the link, check it, setting up, all set, a broken link; Fix
 * my setup). Every decision is the core's (Core, Invite, Bundle), the same as the command line's; this class only asks
 * and shows. Work runs off the event thread, with progress and Cancel.
 */
public final class App {
    public static final String START = "start", HOST_PICK = "host-pick", HOST_NAME = "host-name", HOST_INSTALL = "host-install",
            HOST_DONE = "host-done", JOIN_PASTE = "join-paste", JOIN_CHECK = "join-check", JOIN_INSTALL = "join-install",
            JOIN_DONE = "join-done", JOIN_BAD = "join-bad", FIX = "fix";
    public static final List<String> HOST_STEPS = List.of("Choose your game", "Your name and mods", "Install", "Invite friends");
    public static final List<String> JOIN_STEPS = List.of("Paste the invitation", "Check it", "Set up");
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

    public App(Net net, Core.Context ctx, Path mcdir) {
        this.net = net;
        this.ctx = ctx;
        this.mcdir = mcdir;
        cards.setBackground(WHITE);
        for (String s : List.of(START, HOST_PICK, HOST_NAME, HOST_INSTALL, HOST_DONE, JOIN_PASTE, JOIN_CHECK, JOIN_INSTALL,
                JOIN_DONE, JOIN_BAD, FIX)) {
            JPanel p = new JPanel(new BorderLayout());
            p.setBackground(WHITE);
            screens.put(s, p);
            cards.add(p, s);
        }
        cards.setPreferredSize(new Dimension(W, H));
    }

    /** Opens the window (the event thread). {@code code}: an invitation to show on Join's first screen. */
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
        if (code != null && !code.isBlank()) {
            app.pasted = code.strip();
            app.show(JOIN_PASTE);
        } else app.show(START);
        f.setVisible(true);
    }

    public JComponent root() {
        return cards;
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
        Link remove = new Link("Remove friend play…", 13f, e -> show(FIX));
        Column b = frame(p, null, remove, close);
        b.add(h1("Play Minecraft with your friends"));
        b.add(body("Keep your mods. Invite your friends. Play and talk together.", 15f));
        Column choices = new Column(10, new Insets(0, 0, 0, 0));
        Card host = new Card("Host a game", "Add friend play to a Minecraft you already have, and get a link to send your friends.",
                KeyEvent.VK_H, e -> show(HOST_PICK));
        choices.add(host);
        choices.add(new Card("Join a friend", "Use the invitation link a friend sent you. You get a separate profile that matches theirs.",
                KeyEvent.VK_J, e -> {
                    if (pasted.isEmpty()) pasted = clipboardInvitation();
                    show(JOIN_PASTE);
                }));
        choices.add(new Card("Fix my setup", "Put back anything that went missing after a launcher update.", KeyEvent.VK_F, e -> show(FIX)));
        b.add(choices);
        b.gapAbove(choices, 18);
        b.push();
        b.add(new MarkLine(Mark.DONE, List.of(plain(javaLine != null ? javaLine : javaLine())), 12.5f, MUTED, false, 8));
        firstFocus.put(START, host);
    }

    /** "Running on Java 21 from your Minecraft Launcher. Nothing else to install." for the Java running this. */
    static String javaLine() {
        int v = Runtime.version().feature();
        Path home = Path.of(System.getProperty("java.home"));
        String from = "";
        for (Object[] pl : JavaFinder.places()) {
            if (home.toAbsolutePath().normalize().startsWith(((Path) pl[1]).toAbsolutePath().normalize())) {
                String l = (String) pl[0];
                from = l.startsWith("Minecraft Launcher") ? " from your Minecraft Launcher" : " from " + l;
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
            return s.contains(Invite.JOIN_URL) && s.length() < 4096 ? s : "";
        } catch (Exception e) {
            return "";
        }
    }

    // ── Host 1: choose your game ──────────────────────────────────────────────────────────────────────────────────

    Map<String, Object> bundle() {
        if (bundle == null) bundle = Core.loadBundle(net, null, ctx.bundles);
        return bundle;
    }

    void hostPick(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(START));
        Btn next = new Btn("Next", true, KeyEvent.VK_N, e -> {
            if (chosen != null) show(HOST_NAME);
        });
        Column b = frame(p, rail(HOST_STEPS, 0, false), null, back, next);
        b.add(h1("Which game do you play in?"));
        b.add(body("These are the NeoForge games found on this computer.", 14f));
        if (found == null) found = Instances.discover(mcdir, ctx.roots);
        Column list = new Column(8, new Insets(0, 0, 0, 0));
        ButtonGroup g = new ButtonGroup();
        List<RadioRow> rows = new ArrayList<>();
        Map<String, Object> bd = bundle();
        if (chosen != null && !found.contains(chosen)) chosen = null;
        for (Instances.Instance i : found) {
            boolean ok = Bundle.supports(bd, i.mc);
            boolean moddy = ok && Json.truthy(Json.mapOrEmpty(Bundle.version(bd, i.mc), "moddy").get("release"));
            String detail = i.launcher + " · Minecraft " + i.mc + " · NeoForge " + i.neoforge;
            RadioRow r = new RadioRow(i.name, detail, ok ? null : "Not supported: " + Invite.whyUnsupported(bd, i.mc),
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
        if (found.isEmpty())
            list.add(markBox(Mark.WARN, WARN_TINT, null, new Text(List.of(bold("No NeoForge game was found. "),
                    plain("Make a NeoForge profile or instance in your launcher, or choose its folder below.")), 13.5f, INK, false, 1.5f)));
        b.add(list);
        b.add(b.keepWidth(new Link("My game isn't listed: choose its folder…", 13f, e -> chooseFolder())));
        next.setEnabled(chosen != null);
        for (RadioRow r : rows) if (r.isSelected()) firstFocus.put(HOST_PICK, r);
        if (rows.stream().noneMatch(RadioRow::isSelected)) firstFocus.put(HOST_PICK, next);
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
        chosen = Bundle.supports(bundle(), i.mc) ? i : null;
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
        nm.add(new Text("Friends add you by this name in Essential.", 12.5f, MUTED, false, 1.5f));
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
        Text always = new Text("Always added: Essential (friends, invites, the connection) and Simple Voice Chat.", 12.5f, MUTED, false, 1.5f);
        b.add(always);
        Row legal = new Row(0);
        legal.add(new Text("Read ", 12.5f, MUTED, false, 1.5f));
        legal.add(new Link("Essential's terms", 12.5f, e -> browse("https://essential.gg/terms-of-use")));
        legal.add(new Text(" and ", 12.5f, MUTED, false, 1.5f));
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

    void showNameState() {
        if (nameStatus == null) return;
        String[] words = {"", "Checking…", "Found", "No Java account has this name", "Mojang's name check could not be reached",
                "3 to 16 letters, digits or _"};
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
            hostPlan = Core.planHost(bundle(), chosen, moddyBox.isSelected(), worlds, s -> {});
            Core.sign(hostPlan, who);
        } catch (Refuse r) {
            JOptionPane.showMessageDialog(frame, r.getMessage(), "Can't host this game", JOptionPane.WARNING_MESSAGE);
            return;
        }
        show(HOST_INSTALL);
        Work w = new Work(progress, () -> Core.installHost(hostPlan, net, progress.feedback(running), ctx.cache), () -> show(HOST_DONE));
        running = w;
        w.execute();
    }

    void hostInstall(JPanel p) {
        Btn cancel = new Btn("Cancel", false, KeyEvent.VK_C, e -> cancelOrBack(HOST_NAME));
        Column b = frame(p, rail(HOST_STEPS, 2, false), null, cancel);
        b.add(h1("Adding friend play to " + chosen.name));
        progress = new Progress(cancel);
        progress.task("check", Mark.DONE, "Checked " + chosen.name + ": Minecraft " + chosen.mc + ", NeoForge " + chosen.neoforge);
        for (Core.Spec s : hostPlan.specs) progress.file(s.name, display(hostPlan.bundle, hostPlan.mc, s), shortName(s), s.size);
        progress.task(Core.SHARE_TASK, Mark.TODO, "Look up your other mods on Modrinth");
        progress.task("link", Mark.TODO, "Make your invitation link");
        progress.into(b);
        b.add(body("Your worlds, settings and other mods are not touched. Only these files are added, and Fix my setup can put "
                + "them back.", 13f));
        firstFocus.put(HOST_INSTALL, cancel);
    }

    void cancelOrBack(String back) {
        if (running != null && !running.isDone()) running.cancelled = true;
        else show(back);
    }

    /** "Essential 1.5.2", "Simple Voice Chat 2.6.22", "Moddy the Wish Watch 1.0.9", "Moddy Worlds: the Isle". */
    static String display(Map<String, Object> b, String mc, Core.Spec s) {
        if (s.title != null) return s.title;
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
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9]+(\\.[0-9]+)+)$").matcher(v);
        if (m.find()) v = m.group(1);                       // "neoforge-1.21.8-2.6.22" -> "2.6.22"
        return (mod != null ? mod.get("name") : s.key) + (v.isEmpty() ? "" : " " + v);
    }

    static String shortName(Core.Spec s) {
        if (s.title != null) return s.title;
        if (s.key == null) return s.name;
        if (s.key.equals("moddy")) return "Moddy";
        if (s.key.startsWith("worlds-")) return "Moddy Worlds";
        return s.key.equals("essential") ? "Essential" : s.key.equals("voicechat") ? "Simple Voice Chat" : s.name;
    }

    // ── Host 4: invite friends ────────────────────────────────────────────────────────────────────────────────────

    void hostDone(JPanel p) {
        Btn done = new Btn("Done", true, KeyEvent.VK_D, e -> show(START));
        Column b = frame(p, rail(HOST_STEPS, 3, false), null, done);
        b.add(h1("You're ready to host"));
        b.add(body(hostPlan.shared.shared.isEmpty() && hostPlan.shared.unshared.isEmpty() && hostPlan.shared.error == null
                ? "Send this link to your friends. It shows them how to set up a game that matches yours."
                : "Send this link to your friends: it sets up a game that matches yours.", 14f));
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
        sharedMods(b, hostPlan.shared, chosen.mc);
        Column then = new Column(10, new Insets(4, 0, 0, 0));
        then.add(label("Then"));
        then.add(numbered(1, List.of(plain("Open your launcher and play " + chosen.name + "."))));
        then.add(numbered(2, List.of(plain("In Essential (its menu on the title screen), add each friend by their Java name."))));
        then.add(numbered(3, List.of(plain("Open a world, choose Host/Invite in Essential's menu, and invite them."))));
        if (hostPlan.moddy == null && moddyVersion == null)
            then.add(body("Moddy is not in this invitation: " + Core.noModdyLine(chosen.mc), 12.5f));
        b.add(then);
        p.putClientProperty("copy", copy);
        firstFocus.put(HOST_DONE, copy);
    }

    /** Host 4's words about the host's other mods (F12): how many friends get, and the ones they add themselves. */
    void sharedMods(Column b, moddyfriends.Modrinth.Snapshot sh, String mc) {
        if (sh.error != null) {
            b.add(markBox(Mark.WARN, WARN_TINT, null, new Text("Modrinth could not be reached, so your other mods are not in "
                    + "this link (your friends get the friend-play mods only). Host again later to add them.", 13f, INK, false, 1.5f)));
            return;
        }
        int n = sh.shared.size();
        if (n > 0) b.add(new MarkLine(Mark.DONE, "Your friends get your " + n + " other mod" + (n != 1 ? "s" : "") + " too", 14f));
        List<String> lines = new ArrayList<>();
        String[][] groups = {{moddyfriends.Modrinth.NOT_FOUND, "aren't on Modrinth", "isn't on Modrinth"},
                {moddyfriends.Modrinth.NOT_FOR, "aren't on Modrinth as NeoForge mods", "isn't on Modrinth as a NeoForge mod"},
                {moddyfriends.Modrinth.TOO_MANY, "are past the " + Invite.MAX_MODS + " a link can carry",
                        "is past the " + Invite.MAX_MODS + " a link can carry"}};
        for (String[] g : groups) {
            List<String> l = sh.labels(g[0]);
            if (l.isEmpty()) continue;
            int k = l.size();
            lines.add((k != 1 ? "These " + k + " mods " + g[1] : "This mod " + g[2]) + ", so your friends need to add "
                    + (k != 1 ? "them" : "it") + " themselves: " + names(l, 6) + ".");
        }
        if (sh.deps.size() == 1)
            lines.add(sh.deps.get(0)[0] + " needs " + sh.deps.get(0)[1] + ", which isn't in your link.");
        else if (!sh.deps.isEmpty()) {
            List<String> l = new ArrayList<>();
            for (String[] d : sh.deps) l.add(d[0] + " needs " + d[1]);
            lines.add("Not in your link, but needed: " + names(l, 3) + ".");
        }
        if (lines.isEmpty()) return;
        Column t = new Column(4, new Insets(0, 0, 0, 0));
        for (String line : lines) t.add(new Text(line, 13f, INK, false, 1.45f));
        b.add(markBox(Mark.WARN, WARN_TINT, null, t));
    }

    /** "A, B, C and 4 more". */
    static String names(List<String> l, int most) {
        if (l.size() <= most) return String.join(", ", l);
        return String.join(", ", l.subList(0, most)) + " and " + (l.size() - most) + " more";
    }

    // ── Join 1: paste the link ────────────────────────────────────────────────────────────────────────────────────

    JTextArea pasteArea;

    void joinPaste(JPanel p) {
        Btn back = new Btn("Back", false, KeyEvent.VK_B, e -> show(START));
        Btn next = new Btn("Next", true, KeyEvent.VK_N, e -> checkInvitation(pasteArea.getText()));
        Column b = frame(p, rail(JOIN_STEPS, 0, false), null, back, next);
        b.add(h1("Join a friend"));
        b.add(body("Paste the link your friend sent you. If you opened it on our website first, it is already filled in.", 14f));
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
            showExtra = false;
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
            if (s.optional) continue;
            String d = display(joinPlan.bundle, inv.mc, s);
            String what = "essential".equals(s.key) ? ": friends, invites and the connection"
                    : "voicechat".equals(s.key) ? ": talk while you play" : "";
            items.add(new MarkLine(Mark.DONE, d + what, 14f));
        }
        b.add(items);
        if (!inv.mods.isEmpty()) extraMods(b, items);
        if (inv.moddy == null)
            b.add(body(Json.truthy(Json.mapOrEmpty(Bundle.version(joinPlan.bundle, inv.mc), "moddy").get("release"))
                    ? inv.hostName + " plays without Moddy, so this install has none." : Core.noModdyLine(inv.mc), 12.5f));
        Box note = new Box(TINT, null, new Insets(12, 14, 12, 14), 0);
        List<Run> runs = new ArrayList<>(List.of(plain("This makes a new profile, "), bold(joinPlan.target.name),
                plain(", in your Minecraft Launcher. Your own worlds and mods stay as they are. ")));
        runs.add(plain(joinPlan.prev != null ? "It is already set up: this checks it and puts back anything missing."
                : "First time: about " + estimateMb() + " MB to download."));
        note.add(new Text(runs, 13.5f, INK, false, 1.5f));
        b.add(note);
        firstFocus.put(JOIN_CHECK, go);
    }

    /** Join 2's line for the host's other mods (F12): a count, and a disclosure with their names and what was skipped. */
    void extraMods(Column b, Column items) {
        Invite.Invitation inv = joinPlan.inv;
        Modrinth.Resolved x = joinPlan.extra;
        int n = x.specs.size(), all = inv.mods.size();
        Row r = new Row(10);
        String what = n == all ? n + " other mod" + (n != 1 ? "s" : "") + " from " + inv.hostName + "'s game"
                : n + " of " + inv.hostName + "'s " + all + " other mods";
        MarkLine m = new MarkLine(x.skipped.isEmpty() && x.deps.isEmpty() ? Mark.DONE : Mark.WARN, what, 14f);
        r.add(m);
        List<String> lines = new ArrayList<>();
        for (Core.Spec s : x.specs) lines.add(Modrinth.withNote(s.title, s.note));
        lines.sort(Modrinth.BY_NAME);
        for (String s : x.skipped) lines.add("Not added: " + s);
        for (String s : x.deps) lines.add("Note: " + s);
        JTextArea list = new JTextArea(String.join("\n", lines));
        list.setEditable(false);
        list.setLineWrap(true);
        list.setWrapStyleWord(true);
        list.setFont(font(13f, false));
        list.setForeground(INK);
        list.setBorder(new javax.swing.border.EmptyBorder(6, 8, 6, 8));
        list.getAccessibleContext().setAccessibleName("The other mods");
        javax.swing.JScrollPane box = scrolled(list, 3);
        box.setVisible(showExtra);
        Link toggle = new Link(showExtra ? "Hide the list" : "Show the list", 13f, null);
        toggle.addActionListener(e -> {
            showExtra = !showExtra;
            show(JOIN_CHECK);
        });
        r.add(toggle);
        items.add(r);
        if (showExtra) b.add(box);
    }

    boolean showExtra;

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
        int extra = 0;
        for (Core.Spec s : joinPlan.specs) {
            if (s.optional) {
                extra++;
                progress.group(s.name, EXTRA, display(joinPlan.bundle, inv.mc, s));
            } else progress.file(s.name, display(joinPlan.bundle, inv.mc, s), shortName(s), s.size);
        }
        if (extra > 0)
            progress.task(EXTRA, Mark.TODO, extra + " other mod" + (extra != 1 ? "s" : "") + " from " + inv.hostName + "'s game");
        progress.task("profile", Mark.TODO, "The profile \"" + joinPlan.target.name + "\"");
        progress.into(b);
        b.add(body("Close the Minecraft Launcher while this runs: it rewrites its profile list. Your own worlds and mods are not touched.", 13f));
        firstFocus.put(JOIN_INSTALL, cancel);
    }

    /** The progress row of the host's other mods: one row, however many files. */
    static final String EXTRA = "extra-mods";

    // ── Join 3: all set ───────────────────────────────────────────────────────────────────────────────────────────

    void joinDone(JPanel p) {
        Btn done = new Btn("Done", true, KeyEvent.VK_D, e -> show(START));
        Column b = frame(p, rail(JOIN_STEPS, 2, true), null, done);
        b.add(h1("All set"));
        String hn = joinPlan.inv.hostName;
        Column steps = new Column(10, new Insets(0, 0, 0, 0));
        steps.add(numbered(1, List.of(plain("Open the Minecraft Launcher, pick "), bold(joinPlan.target.name),
                plain(" and press Play. Sign in if it asks."))));
        steps.add(numbered(2, List.of(plain("In Essential (its menu on the title screen), accept " + hn + "'s friend request."))));
        steps.add(numbered(3, List.of(plain("When " + hn + " invites you, join from Essential's invite."))));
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
        b.add(h1("Join a friend"));
        Column t = new Column(4, new Insets(0, 0, 0, 0));
        t.add(new Text(badLink[0], 14.5f, WARN, true, 1.4f));
        t.add(new Text(badLink[1], 13.5f, INK, false, 1.5f));
        b.add(markBox(Mark.WARN, WARN_TINT, null, t));
        firstFocus.put(JOIN_BAD, again);
    }

    // ── Fix my setup ──────────────────────────────────────────────────────────────────────────────────────────────

    /** One install this installer made: its folder, its state, and how the list names it. */
    public static final class Install {
        final Path dir;
        final String name, detail;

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
            if ("guest".equals(st.get("role")))
                out.add(new Install(d, "Play with " + host, "Minecraft Launcher · " + st.get("mc") + " · joined " + host));
            else {
                Instances.Instance i = Instances.identify(d, mcdir, ctx.roots);
                out.add(new Install(d, i != null ? i.name : d.getFileName().toString(),
                        (i != null ? i.launcher : "Minecraft") + " · " + st.get("mc") + " · you host"));
            }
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
        if (fixChosen == null || !installs.contains(fixChosen)) fixChosen = installs.get(0);
        for (Install i : installs) {
            RadioRow r = new RadioRow(i.name, i.detail, null, null, MUTED);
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

    // ── progress and work ─────────────────────────────────────────────────────────────────────────────────────────

    /** The installing screens' bar, its line, and the task list, fed from the core's Feedback on the event thread. */
    public final class Progress {
        final Bar bar = new Bar();
        final Text line = new Text("Starting…", 12.5f, MUTED, false, 1.4f);
        final Map<String, MarkLine> tasks = new LinkedHashMap<>();
        final Map<String, String[]> files = new LinkedHashMap<>();        // name -> {display, short}
        final Map<String, Long> sizes = new LinkedHashMap<>(), got = new LinkedHashMap<>();
        /** Files shown as one row (the host's other mods): file name -> the row's key. */
        final Map<String, String> grouped = new LinkedHashMap<>(), groupTitles = new LinkedHashMap<>();
        int groupSkipped;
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

        void group(String name, String key, String title) {
            grouped.put(name, key);
            groupTitles.put(name, title);
        }

        void into(Column b) {
            host = b;
            Column c = new Column(6, new Insets(0, 0, 0, 0));
            c.add(bar);
            c.add(line);
            b.add(c);
            Column list = new Column(10, new Insets(0, 0, 0, 0));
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
            if (grouped.containsKey(label)) {
                reach(grouped.get(label));
                bar.set(0, true);
                line.set("Downloading " + groupTitles.get(label));
            } else if (files.containsKey(label)) {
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

        /** One of the host's other mods could not be had: the install goes on without it. */
        public void fileSkipped(String name) {
            if (grouped.containsKey(name)) {
                groupSkipped++;
                MarkLine g = tasks.get(grouped.get(name));
                if (g != null) g.set(Mark.WARN, g.text.plainText().replaceFirst(" \\(.*\\)$", "") + " (" + groupSkipped
                        + " could not be downloaded and checked)");
                return;
            }
            MarkLine m = tasks.get(name);
            if (m == null) return;
            String[] f = files.get(name);
            m.set(Mark.WARN, (f != null ? f[0] : name) + " skipped: it could not be downloaded and checked");
            sizes.put(name, 0L);
        }

        public void fileDone(String name) {
            if (grouped.containsKey(name)) {
                reach(grouped.get(name));
                return;
            }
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

                public void fileSkipped(String name, String why) {
                    SwingUtilities.invokeLater(() -> Progress.this.fileSkipped(name));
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
