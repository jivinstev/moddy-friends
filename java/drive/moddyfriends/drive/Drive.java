package moddyfriends.drive;

import java.awt.Component;
import java.awt.Container;
import java.awt.Frame;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import moddyfriends.Invite;

/**
 * Drives the real window on a real desktop, for CI: a Java agent ({@code -javaagent:desktop-drive.jar=OUTDIR}, given to
 * the jar through JAVA_TOOL_OPTIONS so the packaged launch script starts the game's installer exactly as a player's
 * double-click does). It never ships: Build.java builds it into java/build/desktop-drive.jar, apart from the installer.
 *
 * <p>It goes Start, Host 1 (choose your game: the made-up game and a new one made for you), back, Just Moddy (choose
 * a version), back, Join 1 (paste a made-up invitation from the clipboard), Join 2 (check it), and stops before
 * anything is installed. It clicks with java.awt.Robot (falling back to the button's
 * own click when the desktop ignores synthetic input, and saying so) and photographs the window, title bar included,
 * with Robot.createScreenCapture of its bounds; a capture is accepted only when its content matches what the window
 * paints, otherwise it tries macOS's screencapture, then paints the on-screen window's content itself, and records
 * which one worked. OUTDIR gets NN-name.png per screen, drive.log, and result.txt ("PASS ..." or "FAIL ...").
 *
 * <p>The games it lists are a made-up Minecraft Launcher folder it writes into MINECRAFT_DIR, which must be set and
 * empty: it refuses to touch a real one. MODDY_FRIENDS_BUNDLE_DIR, when set, is the folder of bundles the window reads
 * (the system property moddyfriends.bundleDir) in place of the published current.json.
 */
public final class Drive {
    static Path out;
    static PrintWriter log;
    static Robot robot;
    static JFrame frame;
    static final List<String> shots = new ArrayList<>();
    static final List<String> clicks = new ArrayList<>();
    static final boolean MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("mac");

    private Drive() {}

    public static void premain(String arg) throws IOException {
        out = Path.of(arg == null || arg.isEmpty() ? "desktop-shots" : arg).toAbsolutePath();
        Files.createDirectories(out);
        log = new PrintWriter(Files.newBufferedWriter(out.resolve("drive.log"), StandardCharsets.UTF_8), true);
        say("java " + System.getProperty("java.version") + " from " + System.getProperty("java.home") + " ("
                + System.getProperty("java.vendor") + "), " + System.getProperty("os.name") + " " + System.getProperty("os.version"));
        // the bundles the walk reads (F27: the installer downloads the published one; the drive uses the checkout's, so
        // the walk needs neither the network nor a published bundle)
        String bundles = System.getenv("MODDY_FRIENDS_BUNDLE_DIR");
        if (bundles != null && !bundles.isEmpty()) {
            System.setProperty("moddyfriends.bundleDir", bundles);
            say("bundles: " + bundles);
        }
        try {
            fixture();
        } catch (Exception e) {
            finish("FAIL fixture: " + e);
        }
        Thread watchdog = new Thread(() -> {
            sleep(240_000);
            finish("FAIL timed out after 240 s");
        }, "desktop-drive-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        Thread t = new Thread(() -> {
            try {
                steps();
                finish("PASS " + String.join(", ", shots) + "; clicks: " + String.join(", ", clicks));
            } catch (Throwable e) {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                say(sw.toString());
                finish("FAIL " + e);
            }
        }, "desktop-drive");
        t.setDaemon(true);
        t.start();
    }

    static synchronized void say(String s) {
        log.println(s);
        System.err.println("desktop-drive: " + s);
    }

    static synchronized void finish(String result) {
        say(result);
        try {
            Files.writeString(out.resolve("result.txt"), result + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            say("result.txt: " + e);
        }
        Runtime.getRuntime().halt(result.startsWith("PASS") ? 0 : 1);
    }

    /** A made-up Minecraft Launcher folder with one NeoForge 1.21.8 profile, so Host 1 lists a game. */
    static void fixture() throws IOException {
        String dir = System.getenv("MINECRAFT_DIR");
        if (dir == null || dir.isEmpty()) throw new IOException("MINECRAFT_DIR is not set: the drive only uses a made-up one");
        Path mc = Path.of(dir);
        if (Files.exists(mc.resolve("launcher_profiles.json")))
            throw new IOException(mc + " already has a launcher_profiles.json: the drive only uses a made-up folder");
        Path game = mc.resolve("games/desktop-test");
        Files.createDirectories(game.resolve("mods"));
        String json = "{\"profiles\":{\"desktop-test\":{\"name\":\"Desktop Test\",\"lastVersionId\":\"neoforge-21.8.57\",\"gameDir\":\""
                + game.toString().replace("\\", "\\\\") + "\"}}}";
        Files.writeString(mc.resolve("launcher_profiles.json"), json, StandardCharsets.UTF_8);
        say("fixture: " + mc);
    }

    // ── the walk ──────────────────────────────────────────────────────────────────────────────────────────────────

    static void steps() throws Exception {
        frame = waitFor("the window", 90_000, () -> {
            for (Window w : Window.getWindows())
                if (w instanceof JFrame && w.isShowing() && "Moddy: Play with Friends".equals(((Frame) w).getTitle())) return (JFrame) w;
            return null;
        });
        robot = new Robot();
        robot.setAutoDelay(30);
        onEdt(() -> {
            frame.toFront();
            frame.requestFocus();
            return null;
        });
        sleep(1500);
        say("window at " + onEdt(frame::getBounds) + ", screen " + Toolkit.getDefaultToolkit().getScreenSize());

        AbstractButton host = waitFor("Start", 20_000, () -> button("Let friends join my game"));
        capture("01-start");

        click(host, () -> button("Next") != null);
        waitFor("Host 1", 20_000, () -> button("Next"));
        sleep(500);
        capture("02-host-choose-your-game");
        String words = onEdt(() -> words(frame.getContentPane()));
        if (!words.contains("Desktop Test")) throw new IllegalStateException("Host 1 does not list the made-up game: " + words);
        if (!words.contains("A new game made for you")) throw new IllegalStateException("Host 1 does not offer a new game: " + words);

        // the keyboard: Tab moves the focus with a ring, Alt held shows the mnemonic letters (not asserted: a desktop
        // may refuse synthetic keys; the screenshot shows what happened)
        key(KeyEvent.VK_TAB);
        robot.keyPress(KeyEvent.VK_ALT);
        sleep(600);
        capture("03-host-keyboard-focus-and-alt");
        robot.keyRelease(KeyEvent.VK_ALT);
        sleep(300);

        click(button("Back"), () -> button("Just install Moddy") != null);
        AbstractButton solo = waitFor("Start again", 20_000, () -> button("Just install Moddy"));
        click(solo, () -> button("Install") != null);
        waitFor("Just Moddy", 20_000, () -> button("Install"));
        sleep(500);
        capture("04-solo-choose-a-version");
        String soloWords = onEdt(() -> words(frame.getContentPane()));
        if (!soloWords.contains("Minecraft 1.21.8") || !soloWords.contains("Also Play with friends"))
            throw new IllegalStateException("Just Moddy does not offer its versions: " + soloWords);

        click(button("Back"), () -> button("Join a friend's game") != null);
        AbstractButton join = waitFor("Start again", 20_000, () -> button("Join a friend's game"));
        click(join, () -> text() != null);
        JTextComponent area = waitFor("Join 1", 20_000, Drive::text);
        String link = Invite.link(Invite.encode(new Invite.Invitation("ExamplePlayer", "0123456789abcdef0123456789abcdef",
                "1.21.8", "21.8.57", "2026-12-02.2", "1.0.17", List.of())));
        onEdt(() -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(link), null);
            return null;
        });
        sleep(300);
        Point c = onEdt(() -> centre(area));
        robot.mouseMove(c.x, c.y);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        sleep(300);
        int mod = MAC ? KeyEvent.VK_META : KeyEvent.VK_CONTROL;
        chord(mod, KeyEvent.VK_A);
        chord(mod, KeyEvent.VK_V);
        if (!poll(4000, () -> link.equals(onEdtQuiet(() -> area.getText().strip())))) {
            say("paste: the desktop ignored the synthetic keys; pasting with the text area's own paste");
            onEdt(() -> {
                area.requestFocusInWindow();
                area.selectAll();
                area.paste();
                return null;
            });
            clicks.add("paste=paste()");
        } else clicks.add("paste=keys");
        if (!link.equals(onEdt(() -> area.getText().strip()))) throw new IllegalStateException("the invitation was not pasted");
        sleep(400);
        capture("05-join-paste-the-link");

        click(button("Next"), () -> button("Set up my game") != null);
        waitFor("Join 2", 60_000, () -> button("Set up my game"));
        sleep(800);
        capture("06-join-check-it");
        String check = onEdt(() -> words(frame.getContentPane()));
        if (!check.contains("ExamplePlayer")) throw new IllegalStateException("Join 2 does not name the host: " + check);
        say("stopped before installing anything");
    }

    // ── finding and clicking ──────────────────────────────────────────────────────────────────────────────────────

    static AbstractButton button(String text) {
        return onEdtQuiet(() -> find(frame.getContentPane(), AbstractButton.class, b -> text.equals(b.getText())));
    }

    static JTextComponent text() {
        return onEdtQuiet(() -> find(frame.getContentPane(), JTextComponent.class, t -> t.isEditable()));
    }

    interface Test<C> {
        boolean ok(C c);
    }

    static <C> C find(Component c, Class<C> type, Test<C> test) {
        if (!c.isShowing()) return null;
        if (type.isInstance(c) && test.ok(type.cast(c))) return type.cast(c);
        if (c instanceof Container)
            for (Component k : ((Container) c).getComponents()) {
                C f = find(k, type, test);
                if (f != null) return f;
            }
        return null;
    }

    static String words(Component c) {
        StringBuilder b = new StringBuilder();
        if (!c.isShowing()) return "";
        if (c instanceof JComponent) {
            javax.accessibility.AccessibleContext a = c.getAccessibleContext();
            if (a != null && a.getAccessibleName() != null) b.append(a.getAccessibleName()).append('\n');
        }
        if (c instanceof JTextComponent) b.append(((JTextComponent) c).getText()).append('\n');
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) b.append(words(k));
        return b.toString();
    }

    static Point centre(Component c) {
        Point p = c.getLocationOnScreen();
        return new Point(p.x + c.getWidth() / 2, p.y + c.getHeight() / 2);
    }

    /** A real mouse click on {@code b}; when nothing happens (a desktop that drops synthetic input), the button's
     *  own click, recorded in the result. */
    static void click(AbstractButton b, BooleanSupplier happened) throws Exception {
        if (b == null) throw new IllegalStateException("no such button");
        String name = b.getText();
        Point c = onEdt(() -> centre(b));
        robot.mouseMove(c.x, c.y);
        sleep(150);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        if (poll(5000, happened)) {
            clicks.add(name + "=robot");
            return;
        }
        say("click " + name + ": the desktop ignored the synthetic click; using the button's own click");
        onEdt(() -> {
            b.doClick();
            return null;
        });
        clicks.add(name + "=doClick");
    }

    static void key(int k) {
        robot.keyPress(k);
        robot.keyRelease(k);
        sleep(200);
    }

    static void chord(int mod, int k) {
        robot.keyPress(mod);
        robot.keyPress(k);
        robot.keyRelease(k);
        robot.keyRelease(mod);
        sleep(200);
    }

    // ── photographs ──────────────────────────────────────────────────────────────────────────────────────────────

    /** The window, title bar included, as the desktop shows it; the content as the window paints it, to judge. */
    static void capture(String name) throws Exception {
        robot.waitForIdle();
        Rectangle r = onEdt(frame::getBounds);
        Rectangle content = onEdt(() -> {
            Point p = frame.getContentPane().getLocationOnScreen();
            return new Rectangle(p.x - r.x, p.y - r.y, frame.getContentPane().getWidth(), frame.getContentPane().getHeight());
        });
        BufferedImage painted = onEdt(() -> {
            Container cp = frame.getContentPane();
            BufferedImage img = new BufferedImage(cp.getWidth(), cp.getHeight(), BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = img.createGraphics();
            cp.paintAll(g);
            g.dispose();
            return img;
        });
        Path file = out.resolve(name + ".png");
        BufferedImage shot = robot.createScreenCapture(r);
        if (System.getenv("MODDY_DRIVE_KEEP_RAW") != null) ImageIO.write(shot, "png", out.resolve(name + ".raw.png").toFile());
        String how = "robot";
        double d = differs(shot, content, painted);
        for (int retry = 0; retry < 3 && d > 24; retry++) {     // a window still being drawn, or brought to the front
            sleep(1000);
            onEdt(() -> {
                frame.toFront();
                return null;
            });
            robot.waitForIdle();
            shot = robot.createScreenCapture(r);
            d = differs(shot, content, painted);
        }
        say(name + ": Robot capture differs from the painted window by " + String.format(Locale.ROOT, "%.1f", d));
        if (d > 24 && MAC) {
            Path tmp = out.resolve(name + ".screencapture.png");
            Process p = new ProcessBuilder("screencapture", "-x", "-R" + r.x + "," + r.y + "," + r.width + "," + r.height,
                    tmp.toString()).redirectErrorStream(true).start();
            p.waitFor();
            BufferedImage sc = Files.isRegularFile(tmp) ? ImageIO.read(tmp.toFile()) : null;
            Files.deleteIfExists(tmp);
            if (sc != null) {
                if (sc.getWidth() != r.width) {          // a Retina capture: back to the window's points
                    BufferedImage s = new BufferedImage(r.width, r.height, BufferedImage.TYPE_INT_RGB);
                    java.awt.Graphics2D g = s.createGraphics();
                    g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(sc, 0, 0, r.width, r.height, null);
                    g.dispose();
                    sc = s;
                }
                double d2 = differs(sc, content, painted);
                say(name + ": screencapture differs by " + String.format(Locale.ROOT, "%.1f", d2));
                if (d2 <= 24) {
                    shot = sc;
                    d = d2;
                    how = "screencapture";
                }
            }
        }
        if (d > 24) {
            say(name + ": no desktop capture shows the window; painting the on-screen window's content (no title bar)");
            shot = painted;
            how = "paintAll";
        }
        if (shot == null || !ImageIO.write(shot, "png", file.toFile())) throw new IOException("could not write " + file);
        shots.add(name + "=" + how);
    }

    /** Mean difference per channel (0-255) between the capture's content area and the painted content. */
    static double differs(BufferedImage shot, Rectangle content, BufferedImage painted) {
        if (shot == null || content.x < 0 || content.y < 0 || content.x + content.width > shot.getWidth()
                || content.y + content.height > shot.getHeight()) return 999;
        long sum = 0, n = 0;
        for (int y = 0; y < content.height; y += 2)
            for (int x = 0; x < content.width; x += 2) {
                int a = shot.getRGB(content.x + x, content.y + y), b = painted.getRGB(x, y);
                for (int s = 0; s < 24; s += 8) sum += Math.abs(((a >> s) & 255) - ((b >> s) & 255));
                n += 3;
            }
        return n == 0 ? 999 : (double) sum / n;
    }

    // ── waiting and the event thread ──────────────────────────────────────────────────────────────────────────────

    static <V> V waitFor(String what, long ms, Supplier<V> get) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            V v = get.get();
            if (v != null) return v;
            sleep(200);
        }
        throw new IllegalStateException("waited " + ms / 1000 + " s for " + what);
    }

    static boolean poll(long ms, BooleanSupplier ok) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (ok.getAsBoolean()) return true;
            sleep(150);
        }
        return ok.getAsBoolean();
    }

    interface Call<V> {
        V call() throws Exception;
    }

    static <V> V onEdt(Call<V> c) throws Exception {
        AtomicReference<V> v = new AtomicReference<>();
        AtomicReference<Exception> x = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    v.set(c.call());
                } catch (Exception e) {
                    x.set(e);
                }
            });
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(e.getCause());
        }
        if (x.get() != null) throw x.get();
        return v.get();
    }

    static <V> V onEdtQuiet(Call<V> c) {
        try {
            return onEdt(c);
        } catch (Exception e) {
            return null;
        }
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
