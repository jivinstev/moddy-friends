package moddyfriends.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.ActionListener;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.border.AbstractBorder;
import javax.swing.border.EmptyBorder;

/**
 * The windowed installer's look: the approved design's colours and measures, painted by hand on Swing's own
 * components (so focus, Tab order, the default button, mnemonics and screen readers come from Swing). Every component
 * that wraps text reports its height for a width ({@link Flow}), which {@link Column} lays out.
 */
public final class Ui {
    private Ui() {}

    // ── the design's colours ──────────────────────────────────────────────────────────────────────────────────────
    public static final Color INK = new Color(0x1C1B1A), MUTED = new Color(0x5C5853), LINE = new Color(0xDEDBD5),
            ACCENT = new Color(0x7A5C0E), ACCENT_DARK = new Color(0x5A430A), TINT = new Color(0xF6EFD9),
            OK = new Color(0x1E6B3A), WARN = new Color(0x8A3B12), WARN_TINT = new Color(0xFBEEE6),
            FIELD_LINE = new Color(0xB5B0A8), RAIL = new Color(0xFAF9F7), FOOTER = new Color(0xFCFBF9),
            TRACK = new Color(0xECE9E3), WHITE = Color.WHITE, CHROME = new Color(0xEFEDE9), CHROME_INK = new Color(0x3A3835);

    // ── the platform's UI font ────────────────────────────────────────────────────────────────────────────────────
    static String family;

    /** The platform's default UI font family: Segoe UI on Windows, the system font on macOS, the desktop's on Linux. */
    public static synchronized String family() {
        if (family != null) return family;
        List<String> want = new ArrayList<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!GraphicsEnvironment.isHeadless()) {
            Object gtk = Toolkit.getDefaultToolkit().getDesktopProperty("gnome.Gtk/FontName");
            if (gtk instanceof String) want.add(((String) gtk).replaceAll("\\s+[0-9.]+$", ""));
        }
        if (os.startsWith("windows")) want.addAll(List.of("Segoe UI", "Tahoma"));
        else if (os.startsWith("mac")) want.addAll(List.of(".AppleSystemUIFont", "SF Pro Text", "Helvetica Neue", "Lucida Grande"));
        else want.addAll(List.of("Cantarell", "Ubuntu", "Noto Sans", "Liberation Sans", "DejaVu Sans"));
        Set<String> have = new HashSet<>(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        for (String f : want) if (have.contains(f)) return family = f;
        return family = Font.DIALOG;
    }

    public static Font font(float px, boolean bold) {
        return new Font(family(), bold ? Font.BOLD : Font.PLAIN, 12).deriveFont(px);
    }

    public static Font mono(float px) {
        return new Font(Font.MONOSPACED, Font.PLAIN, 12).deriveFont(px);
    }

    /** Text is measured and drawn in one context (anti-aliased, fractional), so words land where they were measured. */
    public static final java.awt.font.FontRenderContext FRC = new java.awt.font.FontRenderContext(null, true, true);

    public static float width(Font f, String s) {
        return (float) f.getStringBounds(s, FRC).getWidth();
    }

    public static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        return g2;
    }

    // ── layout ────────────────────────────────────────────────────────────────────────────────────────────────────

    /** A component whose height depends on the width it is given (wrapped text, a column of them). */
    public interface Flow {
        int heightFor(int width);
    }

    /** Height of any component at a width: a Flow's own answer, else its preferred height. */
    public static int heightOf(Component c, int width) {
        return c instanceof Flow ? ((Flow) c).heightFor(width) : c.getPreferredSize().height;
    }

    /**
     * Children stacked top to bottom, each the full width (or its preferred width when {@link #keepWidth} holds it),
     * {@code gap} apart; children after a {@link #push()} marker sit at the bottom (CSS margin-top:auto).
     */
    public static class Column extends JPanel implements Flow {
        final int gap;
        final Set<Component> natural = new HashSet<>();
        final Set<Component> extraGapBefore = new HashSet<>();
        final java.util.Map<Component, Integer> gapBefore = new java.util.HashMap<>();
        Component pushAt;

        public Column(int gap, Insets pad) {
            this.gap = gap;
            setOpaque(false);
            setBorder(new EmptyBorder(pad));
            setLayout(new LayoutManager() {
                public void addLayoutComponent(String n, Component c) {}

                public void removeLayoutComponent(Component c) {}

                public Dimension preferredLayoutSize(Container p) {
                    int w = Math.max(getWidth(), 300);
                    return new Dimension(w, heightFor(w));
                }

                public Dimension minimumLayoutSize(Container p) {
                    return preferredLayoutSize(p);
                }

                public void layoutContainer(Container p) {
                    Insets in = getInsets();
                    int w = getWidth() - in.left - in.right;
                    int y = in.top;
                    List<Component> vis = visible();
                    int split = pushAt == null ? vis.size() : vis.indexOf(pushAt);
                    if (split < 0) split = vis.size();
                    for (int k = 0; k < split; k++) y = place(vis.get(k), in.left, y, w, k == 0) + gap;
                    int tail = 0;
                    for (int k = split; k < vis.size(); k++) tail += heightOf(vis.get(k), w) + (k > split ? gapOf(vis.get(k)) : 0);
                    y = Math.max(y, getHeight() - in.bottom - tail);
                    for (int k = split; k < vis.size(); k++) y = place(vis.get(k), in.left, y, w, k == split) + gap;
                }
            });
        }

        int gapOf(Component c) {
            return gapBefore.getOrDefault(c, gap);
        }

        int place(Component c, int x, int y, int w, boolean first) {
            if (!first) y += gapOf(c) - gap;
            int h = heightOf(c, w);
            int cw = natural.contains(c) ? Math.min(w, c.getPreferredSize().width) : w;
            c.setBounds(x, y, cw, h);
            return y + h;
        }

        List<Component> visible() {
            List<Component> l = new ArrayList<>();
            for (Component c : getComponents()) if (c.isVisible()) l.add(c);
            return l;
        }

        /** Children added after this sit at the bottom of the column. */
        public Column push() {
            Component marker = new JPanel();
            marker.setPreferredSize(new Dimension(0, 0));
            ((JComponent) marker).setOpaque(false);
            add(marker);
            pushAt = marker;
            return this;
        }

        /** The child keeps its preferred width (a button in a column). */
        public <C extends Component> C keepWidth(C c) {
            natural.add(c);
            return c;
        }

        /** The gap above {@code c} is {@code px} instead of the column's gap. */
        public <C extends Component> C gapAbove(C c, int px) {
            gapBefore.put(c, px);
            return c;
        }

        @Override
        public int heightFor(int width) {
            Insets in = getInsets();
            int w = width - in.left - in.right, h = in.top + in.bottom;
            List<Component> vis = visible();
            for (int k = 0; k < vis.size(); k++) h += heightOf(vis.get(k), w) + (k > 0 ? gapOf(vis.get(k)) : 0);
            return h;
        }
    }

    /** Children left to right, vertically centred, {@code gap} apart; the one marked {@link #grow} takes the rest. */
    public static class Row extends JPanel implements Flow {
        final int gap;
        Component grower;
        boolean top;

        public Row(int gap) {
            this.gap = gap;
            setOpaque(false);
            setLayout(new LayoutManager() {
                public void addLayoutComponent(String n, Component c) {}

                public void removeLayoutComponent(Component c) {}

                public Dimension preferredLayoutSize(Container p) {
                    int w = 0, h = 0;
                    for (Component c : getComponents()) {
                        if (!c.isVisible()) continue;
                        Dimension d = c.getPreferredSize();
                        w += d.width + (w > 0 ? gap : 0);
                        h = Math.max(h, d.height);
                    }
                    Insets in = getInsets();
                    return new Dimension(w + in.left + in.right, h + in.top + in.bottom);
                }

                public Dimension minimumLayoutSize(Container p) {
                    return preferredLayoutSize(p);
                }

                public void layoutContainer(Container p) {
                    Insets in = getInsets();
                    int fixed = 0, n = 0;
                    for (Component c : getComponents()) {
                        if (!c.isVisible()) continue;
                        if (c != grower) fixed += c.getPreferredSize().width;
                        n++;
                    }
                    int avail = getWidth() - in.left - in.right;
                    int growW = Math.max(0, avail - fixed - gap * Math.max(0, n - 1));
                    int x = in.left, ih = getHeight() - in.top - in.bottom;
                    for (Component c : getComponents()) {
                        if (!c.isVisible()) continue;
                        int w = c == grower ? growW : c.getPreferredSize().width;
                        int h = c == grower ? heightOf(c, w) : c.getPreferredSize().height;
                        h = Math.min(h, ih);
                        c.setBounds(x, in.top + (top ? 0 : (ih - h) / 2), w, h);
                        x += w + gap;
                    }
                }
            });
        }

        public <C extends Component> C grow(C c) {
            grower = c;
            return c;
        }

        public Row alignTop() {
            top = true;
            return this;
        }

        @Override
        public int heightFor(int width) {
            Insets in = getInsets();
            int fixed = 0, n = 0, h = 0;
            for (Component c : getComponents()) {
                if (!c.isVisible()) continue;
                if (c != grower) {
                    fixed += c.getPreferredSize().width;
                    h = Math.max(h, c.getPreferredSize().height);
                }
                n++;
            }
            if (grower != null && grower.isVisible())
                h = Math.max(h, heightOf(grower, Math.max(0, width - in.left - in.right - fixed - gap * Math.max(0, n - 1))));
            return h + in.top + in.bottom;
        }
    }

    // ── text ──────────────────────────────────────────────────────────────────────────────────────────────────────

    /** A run of text in one style: bold, and a colour (null = the block's). */
    public static final class Run {
        final String text;
        final boolean bold;
        final Color color;

        Run(String text, boolean bold, Color color) {
            this.text = text;
            this.bold = bold;
            this.color = color;
        }
    }

    public static Run plain(String t) {
        return new Run(t, false, null);
    }

    public static Run bold(String t) {
        return new Run(t, true, null);
    }

    public static Run colored(String t, Color c, boolean bold) {
        return new Run(t, bold, c);
    }

    /** Wrapped text: runs of plain and bold, one colour, one size, the design's line height. */
    public static class Text extends JComponent implements Flow {
        @Override
        public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null)
                accessibleContext = new AccessibleJComponent() {
                    @Override
                    public javax.accessibility.AccessibleRole getAccessibleRole() {
                        return javax.accessibility.AccessibleRole.LABEL;
                    }
                };
            return accessibleContext;
        }

        List<Run> runs;
        final float px, lineHeight;
        Color color;
        final boolean boldAll;
        /** The index in the text of a mnemonic letter to underline while the letters are shown; -1: none. */
        int underline = -1;

        public Text(String s, float px, Color color, boolean bold, float lineHeight) {
            this(List.of(plain(s)), px, color, bold, lineHeight);
        }

        public Text(List<Run> runs, float px, Color color, boolean bold, float lineHeight) {
            this.runs = runs;
            this.px = px;
            this.color = color;
            this.boldAll = bold;
            this.lineHeight = lineHeight;
            getAccessibleContext().setAccessibleName(plainText());
        }

        public void set(String s) {
            set(List.of(plain(s)));
        }

        public void set(List<Run> r) {
            runs = r;
            getAccessibleContext().setAccessibleName(plainText());
            revalidate();
            repaint();
        }

        public void setColor(Color c) {
            color = c;
            repaint();
        }

        public String plainText() {
            StringBuilder b = new StringBuilder();
            for (Run r : runs) b.append(r.text);
            return b.toString();
        }

        Font fontOf(Run r) {
            return font(px, boldAll || r.bold);
        }

        /** Words (with the run each came from and their x) laid into lines no wider than {@code width}. */
        List<List<Object[]>> lines(int width) {
            List<List<Object[]>> lines = new ArrayList<>();
            List<Object[]> line = new ArrayList<>();
            float x = 0;
            for (Run r : runs) {
                Font f = fontOf(r);
                float space = width(f, " ");
                String[] parts = r.text.split("(?<=\\n)|(?=\\n)|(?<= )|(?= )", -1);
                for (String w : parts) {
                    if (w.isEmpty()) continue;
                    if (w.equals("\n")) {
                        lines.add(line);
                        line = new ArrayList<>();
                        x = 0;
                        continue;
                    }
                    if (w.equals(" ")) {
                        if (!line.isEmpty() || lines.isEmpty()) x += space;     // a space is dropped only at a wrap
                        continue;
                    }
                    float ww = width(f, w);
                    if (x + ww > width && !line.isEmpty()) {
                        lines.add(line);
                        line = new ArrayList<>();
                        x = 0;
                    }
                    line.add(new Object[]{w, r, x});
                    x += ww;
                }
            }
            lines.add(line);
            return lines;
        }

        int lineHeightPx() {
            return Math.round(px * lineHeight);
        }

        @Override
        public int heightFor(int width) {
            return lines(Math.max(width, 10)).size() * lineHeightPx();
        }

        @Override
        public Dimension getPreferredSize() {
            if (isPreferredSizeSet()) return super.getPreferredSize();
            float w = 0;
            for (Run r : runs) w += width(fontOf(r), r.text);
            return new Dimension((int) Math.ceil(w) + 1, lineHeightPx());
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int lh = lineHeightPx(), y = 0, at = 0;
            String all = underline >= 0 ? plainText() : "";
            for (List<Object[]> line : lines(getWidth())) {
                for (Object[] w : line) {
                    Run r = (Run) w[1];
                    String word = (String) w[0];
                    g2.setFont(fontOf(r));
                    FontMetrics fm = g2.getFontMetrics();
                    int base = y + (lh - (fm.getAscent() + fm.getDescent())) / 2 + fm.getAscent();
                    g2.setColor(r.color != null ? r.color : isEnabled() ? color : MUTED);
                    g2.drawString(word, (Float) w[2], base);
                    if (underline >= 0) {
                        int i = all.indexOf(word, at);
                        if (i >= 0) {
                            if (underline >= i && underline < i + word.length())
                                mnemonicLine(g2, fm, word, underline - i, (Float) w[2], base);
                            at = i + word.length();
                        }
                    }
                }
                y += lh;
            }
            g2.dispose();
        }
    }

    public static Text h1(String s) {
        return new Text(s, 22f, INK, true, 1.2f);
    }

    public static Text body(String s, float px) {
        return new Text(s, px, MUTED, false, 1.5f);
    }

    // ── icons ─────────────────────────────────────────────────────────────────────────────────────────────────────

    public enum Mark { DONE, CURRENT, TODO, WARN, NONE }

    /** The design's 16 px step marks: a green tick, an accent dot, a grey ring, a warning triangle. */
    public static void paintMark(Graphics2D g, Mark m, int x, int y, float size) {
        float s = size / 16f;
        g = (Graphics2D) g.create();
        g.translate(x, y);
        g.scale(s, s);
        switch (m) {
            case DONE:
                g.setColor(OK);
                g.setStroke(new BasicStroke(1.5f));
                g.draw(new Ellipse2D.Float(0.75f, 0.75f, 14.5f, 14.5f));
                Path2D.Float p = new Path2D.Float();
                p.moveTo(4.8, 8.3);
                p.lineTo(6.9, 10.4);
                p.lineTo(11.2, 5.8);
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(p);
                break;
            case CURRENT:
                g.setColor(ACCENT);
                g.setStroke(new BasicStroke(1.5f));
                g.draw(new Ellipse2D.Float(0.75f, 0.75f, 14.5f, 14.5f));
                g.fill(new Ellipse2D.Float(4.8f, 4.8f, 6.4f, 6.4f));
                break;
            case TODO:
                g.setColor(FIELD_LINE);
                g.setStroke(new BasicStroke(1.5f));
                g.draw(new Ellipse2D.Float(0.75f, 0.75f, 14.5f, 14.5f));
                break;
            case WARN:
                g.setColor(WARN);
                g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                Path2D.Float t = new Path2D.Float();
                t.moveTo(8, 1.8);
                t.lineTo(14.7, 13.4);
                t.lineTo(1.3, 13.4);
                t.closePath();
                g.draw(t);
                g.draw(new java.awt.geom.Line2D.Float(8f, 6.2f, 8f, 9.8f));
                g.fill(new Ellipse2D.Float(7.2f, 11f, 1.6f, 1.6f));
                break;
            default:
                break;
        }
        g.dispose();
    }

    /** A mark and a line of text: a step in the rail, a task, a checked item. */
    public static class MarkLine extends JComponent implements Flow {
        @Override
        public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null)
                accessibleContext = new AccessibleJComponent() {
                    @Override
                    public javax.accessibility.AccessibleRole getAccessibleRole() {
                        return javax.accessibility.AccessibleRole.LABEL;
                    }
                };
            return accessibleContext;
        }

        Mark mark;
        final Text text;
        final int gap;

        public MarkLine(Mark mark, List<Run> runs, float px, Color color, boolean bold, int gap) {
            this.mark = mark;
            this.gap = gap;
            text = new Text(runs, px, color, bold, 1.45f);
            setLayout(null);
            add(text);
            getAccessibleContext().setAccessibleName(text.plainText());
        }

        public MarkLine(Mark mark, String s, float px) {
            this(mark, List.of(plain(s)), px, INK, false, 10);
        }

        public void set(Mark m, String s) {
            mark = m;
            text.set(s);
            repaint();
        }

        @Override
        public int heightFor(int width) {
            return Math.max(16, text.heightFor(width - 16 - gap));
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension d = text.getPreferredSize();
            return new Dimension(16 + gap + d.width, Math.max(16, d.height));
        }

        @Override
        public void doLayout() {
            text.setBounds(16 + gap, 0, getWidth() - 16 - gap, getHeight());
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int lh = text.lineHeightPx();
            paintMark(g2, mark, 0, Math.max(0, (Math.min(lh, getHeight()) - 16) / 2), 16);
            g2.dispose();
        }
    }

    /** The left step rail: done steps ticked, the current one bold with a dot, the rest grey rings. */
    public static Column rail(List<String> steps, int current, boolean allDone) {
        Column c = new Column(16, new Insets(24, 20, 24, 20)) {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(RAIL);
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setColor(LINE);
                g.fillRect(getWidth() - 1, 0, 1, getHeight());
            }
        };
        c.setOpaque(true);
        c.setPreferredSize(new Dimension(196, 10));
        for (int k = 0; k < steps.size(); k++) {
            Mark m = allDone || k < current ? Mark.DONE : k == current ? Mark.CURRENT : Mark.TODO;
            c.add(new MarkLine(m, List.of(plain(steps.get(k))), 13.5f, m == Mark.TODO ? MUTED : INK, m == Mark.CURRENT, 10));
        }
        c.getAccessibleContext().setAccessibleName("Step " + (current + 1) + " of " + steps.size() + ": " + steps.get(Math.min(current, steps.size() - 1)));
        return c;
    }

    // ── buttons, links, choices ───────────────────────────────────────────────────────────────────────────────────

    // ── keyboard focus and mnemonics, shown the way the platforms show them ──────────────────────────────────────

    /** The focus came from the keyboard (Tab, an arrow, a letter) rather than a click: only then is a ring drawn. */
    static volatile boolean keyboardFocus;
    /** Alt (Option on a Mac) is held: the mnemonic letters are underlined, as Windows and the desktops do. */
    static volatile boolean altHeld;
    /** For screenshots, which have no real focus or keyboard: the component painted as keyboard-focused, and whether
     * the mnemonic letters are shown. */
    public static volatile Component pretendFocus;
    public static volatile boolean pretendAlt;

    /** Whether {@code c} shows a focus ring now: it has the focus, and the focus came from the keyboard. */
    public static boolean focusShown(Component c) {
        return c == pretendFocus || (keyboardFocus && c.isFocusOwner());
    }

    public static boolean mnemonicsShown() {
        return altHeld || pretendAlt;
    }

    /** Watches the keyboard and the mouse for {@link #focusShown} and {@link #mnemonicsShown} (once, at start). */
    public static void watchInput() {
        Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
            boolean kb = keyboardFocus, alt = altHeld;
            if (e instanceof KeyEvent k) {
                int code = k.getKeyCode();
                boolean isAlt = code == KeyEvent.VK_ALT || code == KeyEvent.VK_ALT_GRAPH;
                if (k.getID() == KeyEvent.KEY_PRESSED) {
                    if (isAlt) alt = true;
                    else if (code != KeyEvent.VK_SHIFT && code != KeyEvent.VK_CONTROL && code != KeyEvent.VK_META) kb = true;
                } else if (k.getID() == KeyEvent.KEY_RELEASED && isAlt) alt = false;
            } else if (e instanceof MouseEvent m) {
                if (m.getID() == MouseEvent.MOUSE_PRESSED) kb = false;
            } else if (e.getID() == java.awt.event.WindowEvent.WINDOW_LOST_FOCUS
                    || e.getID() == java.awt.event.WindowEvent.WINDOW_DEACTIVATED) alt = false;
            if (kb != keyboardFocus || alt != altHeld) {
                keyboardFocus = kb;
                altHeld = alt;
                for (java.awt.Window w : java.awt.Window.getWindows()) w.repaint();
            }
        }, java.awt.AWTEvent.KEY_EVENT_MASK | java.awt.AWTEvent.MOUSE_EVENT_MASK | java.awt.AWTEvent.WINDOW_EVENT_MASK
                | java.awt.AWTEvent.WINDOW_FOCUS_EVENT_MASK);
    }

    /** The keyboard-focus ring: 2 px of accent, drawn inside the component's bounds (a ring past them is clipped). */
    static void focusRing(Graphics2D g, float inset, float w, float h, float arc, Color c) {
        g.setColor(c);
        g.setStroke(new BasicStroke(2f));
        g.draw(new RoundRectangle2D.Float(inset + 1, inset + 1, w - 2 * inset - 2, h - 2 * inset - 2, arc, arc));
    }

    /** The mnemonic letter's underline under {@code text} drawn at (x, baseline), when the letters are shown. */
    static void mnemonicLine(Graphics2D g, FontMetrics fm, String text, int index, float x, int baseline) {
        if (!mnemonicsShown() || index < 0 || index >= text.length()) return;
        float from = x + fm.stringWidth(text.substring(0, index));
        float w = fm.stringWidth(text.substring(index, index + 1));
        g.fill(new java.awt.geom.Rectangle2D.Float(from, baseline + Math.max(1.5f, fm.getDescent() / 3f), w, 1.2f));
    }

    /** The design's 36 px button: accent-filled (primary) or white with a grey line. */
    public static class Btn extends JButton {
        final boolean primary;
        boolean hover;

        public Btn(String text, boolean primary, int mnemonic, ActionListener a) {
            super(text);
            this.primary = primary;
            setFont(font(14f, true));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            if (mnemonic != 0) setMnemonic(mnemonic);
            if (a != null) addActionListener(a);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(getFontMetrics(getFont()).stringWidth(getText()) + 38, 36);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int w = getWidth(), h = getHeight();
            boolean on = isEnabled();
            Color fill = primary ? (on ? (hover || getModel().isPressed() ? ACCENT_DARK : ACCENT) : new Color(0xC9BC98)) : WHITE;
            g2.setColor(fill);
            g2.fill(new RoundRectangle2D.Float(0, 0, w, h, 12, 12));
            g2.setColor(primary ? fill : hover && on ? MUTED : FIELD_LINE);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, 12, 12));
            if (focusShown(this)) {
                focusRing(g2, 0, w, h, 12, primary ? ACCENT_DARK : ACCENT);
                if (primary) {
                    g2.setColor(WHITE);
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(new RoundRectangle2D.Float(2.5f, 2.5f, w - 5, h - 5, 9, 9));
                }
            }
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(primary ? WHITE : on ? INK : MUTED);
            int tx = (w - fm.stringWidth(getText())) / 2, ty = (h - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(getText(), tx, ty);
            mnemonicLine(g2, fm, getText(), getDisplayedMnemonicIndex(), tx, ty);
            g2.dispose();
        }
    }

    /** A link: accent text, underlined on hover and focus; Enter or Space runs it. */
    public static class Link extends JButton implements Flow {
        boolean hover;
        final float px;

        public Link(String text, float px, ActionListener a) {
            super(text);
            this.px = px;
            setFont(font(px, false));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            if (a != null) addActionListener(a);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
            enterPresses(this);
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            return new Dimension(fm.stringWidth(getText()) + 2, Math.round(px * 1.5f));
        }

        @Override
        public int heightFor(int width) {
            return getPreferredSize().height;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2.setColor(hover ? ACCENT_DARK : ACCENT);
            g2.drawString(getText(), 1, y);
            if (hover || focusShown(this)) g2.fillRect(1, y + 2, fm.stringWidth(getText()), 1);
            g2.dispose();
        }
    }

    /** Enter as well as Space presses a focused button (a link, a card). */
    static void enterPresses(AbstractButton b) {
        b.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "moddy-press");
        b.getActionMap().put("moddy-press", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (b.isEnabled()) b.doClick();
            }
        });
    }

    /** A Start screen choice: a bordered card with an accent title and a muted line. */
    public static class Card extends JButton implements Flow {
        final Text title, line;
        boolean hover;

        public Card(String t, String l, int mnemonic, ActionListener a) {
            super(t);
            title = new Text(t, 16f, ACCENT, true, 1.3f);
            line = new Text(l, 13.5f, MUTED, false, 1.45f);
            setLayout(null);
            add(title);
            add(line);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setMnemonic(mnemonic);
            title.underline = getDisplayedMnemonicIndex();
            getAccessibleContext().setAccessibleName(t);
            getAccessibleContext().setAccessibleDescription(l);
            if (a != null) addActionListener(a);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
            enterPresses(this);
        }

        @Override
        public int heightFor(int width) {
            return 16 + title.heightFor(width - 36) + 6 + line.heightFor(width - 36) + 16;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(400, heightFor(400));
        }

        @Override
        public void doLayout() {
            int w = getWidth() - 36, h1 = title.heightFor(w);
            title.setBounds(18, 16, w, h1);
            line.setBounds(18, 16 + h1 + 6, w, line.heightFor(w));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            g2.setColor(hover ? new Color(0xFDFBF6) : WHITE);
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 16, 16));
            boolean ring = focusShown(this);
            g2.setColor(hover || ring ? ACCENT : LINE);
            g2.setStroke(new BasicStroke(ring ? 2f : 1f));
            float o = ring ? 1f : 0.5f;
            g2.draw(new RoundRectangle2D.Float(o, o, getWidth() - 2 * o, getHeight() - 2 * o, 16, 16));
            g2.dispose();
        }
    }

    /**
     * A radio row: a bordered row with a radio dot, a bold name, a muted detail, an optional note line (a reason it
     * cannot be chosen, in the warning colour) and an optional badge on the right. The chosen row has a 2 px accent
     * border. Up and Down move the choice; a disabled row is skipped.
     */
    public static class RadioRow extends JRadioButton implements Flow {
        final Text name, detail, note, badge;
        /** A player's face after the round mark (a friend on the list); null: none. */
        Face face;
        /** Drawn greyed like a disabled row while it can still be chosen (an install that can be removed, not fixed). */
        public boolean dim;

        boolean greyed() {
            return dim || !isEnabled();
        }

        public RadioRow(String n, String d, String noteText, String badgeText, Color badgeColor) {
            super(n);
            name = new Text(n, 14.5f, INK, true, 1.3f);
            detail = new Text(d, 12.5f, MUTED, false, 1.35f);
            note = noteText == null ? null : new Text(noteText, 12.5f, WARN, false, 1.35f);
            badge = badgeText == null ? null : new Text(badgeText, 12f, badgeColor, true, 1.3f);
            setLayout(null);
            add(name);
            add(detail);
            if (note != null) add(note);
            if (badge != null) add(badge);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            getAccessibleContext().setAccessibleName(n);
            getAccessibleContext().setAccessibleDescription(d + (noteText != null ? ". " + noteText : "") + (badgeText != null ? ". " + badgeText : ""));
            addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    repaint();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    repaint();
                }
            });
        }

        /** Shows {@code img} (null: an empty square until it arrives) after the round mark. -> the face, to fill in later. */
        public Face face(Image img) {
            face = new Face(32);
            face.set(img);
            add(face);
            return face;
        }

        int faceWidth() {
            return face != null ? 32 + 12 : 0;
        }

        int textWidth(int width) {
            return width - 14 - 16 - 12 - 14 - faceWidth() - (badge != null ? badge.getPreferredSize().width + 12 : 0);
        }

        @Override
        public int heightFor(int width) {
            int w = textWidth(width);
            int h = name.heightFor(w) + 2 + detail.heightFor(w) + (note != null ? 2 + note.heightFor(w) : 0);
            return Math.max(h, face != null ? 32 : 20) + 20;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(400, heightFor(400));
        }

        @Override
        public void doLayout() {
            int x = 14 + 16 + 12 + faceWidth(), w = textWidth(getWidth()), y = 10;
            if (face != null) face.setBounds(14 + 16 + 12, (getHeight() - 32) / 2, 32, 32);
            int h0 = name.heightFor(w);
            name.setBounds(x, y, w, h0);
            y += h0 + 2;
            int h1 = detail.heightFor(w);
            detail.setBounds(x, y, w, h1);
            y += h1 + 2;
            if (note != null) note.setBounds(x, y, w, note.heightFor(w));
            if (badge != null) {
                Dimension d = badge.getPreferredSize();
                badge.setBounds(getWidth() - 14 - d.width, (getHeight() - d.height) / 2, d.width, d.height);
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            if (greyed()) g2.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.55f));
            boolean sel = isSelected();
            g2.setColor(WHITE);
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 16, 16));
            g2.setColor(sel ? ACCENT : LINE);
            float sw = sel ? 2f : 1f, o = sw / 2;
            g2.setStroke(new BasicStroke(sw));
            g2.draw(new RoundRectangle2D.Float(o, o, getWidth() - sw, getHeight() - sw, 16, 16));
            // the chosen row's 2 px border is the design's mark; keyboard focus adds a ring inside it (never a ring
            // around the row, which its parent clips into a broken outline)
            if (isEnabled() && focusShown(this))
                focusRing(g2, sel ? 3 : 2, getWidth(), getHeight(), 12, sel ? new Color(0x66, 0x4D, 0x0C, 110) : ACCENT);
            int cy = getHeight() / 2 - 8;
            g2.setStroke(new BasicStroke(1.2f));
            g2.setColor(sel ? ACCENT : FIELD_LINE);
            g2.draw(new Ellipse2D.Float(14.6f, cy + 0.6f, 14.8f, 14.8f));
            if (sel) g2.fill(new Ellipse2D.Float(18f, cy + 4f, 8f, 8f));
            g2.dispose();
            if (!isEnabled()) {
                name.setEnabled(true);
            }
        }

        @Override
        protected void paintChildren(Graphics g) {
            if (!greyed()) {
                super.paintChildren(g);
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.55f));
            super.paintChildren(g2);
            g2.dispose();
        }
    }

    /** Up/Down (and Left/Right) move a group's choice among its enabled rows. */
    public static void arrowKeys(ButtonGroup group, List<? extends AbstractButton> rows) {
        for (AbstractButton b : rows) {
            for (int[] k : new int[][]{{KeyEvent.VK_DOWN, 1}, {KeyEvent.VK_RIGHT, 1}, {KeyEvent.VK_UP, -1}, {KeyEvent.VK_LEFT, -1}}) {
                String name = "moddy-move-" + k[1];
                b.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(k[0], 0), name);
                b.getActionMap().put(name, new AbstractAction() {
                    @Override
                    public void actionPerformed(java.awt.event.ActionEvent e) {
                        int i = rows.indexOf(b);
                        for (int n = 1; n <= rows.size(); n++) {
                            AbstractButton t = rows.get(Math.floorMod(i + k[1] * n, rows.size()));
                            if (t.isEnabled()) {
                                t.setSelected(true);
                                t.requestFocusInWindow();
                                for (ActionListener l : t.getActionListeners()) l.actionPerformed(e);
                                return;
                            }
                        }
                    }
                });
            }
        }
        group.getElements();
    }

    /** A checkbox row: an accent box, a bold name and a muted line under it. */
    public static class CheckRow extends JCheckBox implements Flow {
        final Text name, line;

        public CheckRow(String n, String l, boolean on) {
            super(n, on);
            name = new Text(n, 14f, INK, true, 1.35f);
            line = new Text(l, 12.5f, MUTED, false, 1.4f);
            setLayout(null);
            add(name);
            add(line);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            getAccessibleContext().setAccessibleName(n);
            getAccessibleContext().setAccessibleDescription(l);
            addChangeListener(e -> repaint());
        }

        public void setLine(String l, Color c) {
            line.set(l);
            line.setColor(c);
            getAccessibleContext().setAccessibleDescription(l);
        }

        @Override
        public int heightFor(int width) {
            return name.heightFor(width - 26) + 1 + line.heightFor(width - 26);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(400, heightFor(400));
        }

        @Override
        public void doLayout() {
            int w = getWidth() - 26, h = name.heightFor(w);
            name.setBounds(26, 0, w, h);
            line.setBounds(26, h + 1, w, line.heightFor(w));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            if (!isEnabled()) g2.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.55f));
            boolean on = isSelected();
            g2.setColor(on ? ACCENT : WHITE);
            g2.fill(new RoundRectangle2D.Float(0, 3, 16, 16, 5, 5));
            boolean ring = focusShown(this);
            g2.setColor(on || ring ? (ring && on ? ACCENT_DARK : ACCENT) : FIELD_LINE);
            g2.setStroke(new BasicStroke(ring ? 2f : 1.2f));
            g2.draw(ring ? new RoundRectangle2D.Float(1f, 4f, 14f, 14f, 5, 5) : new RoundRectangle2D.Float(0.6f, 3.6f, 14.8f, 14.8f, 5, 5));
            if (on) {
                g2.setColor(WHITE);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                Path2D.Float p = new Path2D.Float();
                p.moveTo(4, 11.2);
                p.lineTo(7, 14.2);
                p.lineTo(12.2, 8);
                g2.draw(p);
            }
            g2.dispose();
        }

        @Override
        protected void paintChildren(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            if (!isEnabled()) g2.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.55f));
            super.paintChildren(g2);
            g2.dispose();
        }
    }

    // ── fields ────────────────────────────────────────────────────────────────────────────────────────────────────

    /** The design's input border: 1 px grey, 6 px corners, accent when focused. */
    public static final class FieldBorder extends AbstractBorder {
        final int padX, padY;

        public FieldBorder(int padX, int padY) {
            this.padX = padX;
            this.padY = padY;
        }

        @Override
        public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
            Graphics2D g2 = smooth(g);
            boolean f = c.isFocusOwner();
            g2.setColor(f ? ACCENT : FIELD_LINE);
            g2.setStroke(new BasicStroke(f ? 1.5f : 1f));
            g2.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, w - 1, h - 1, 12, 12));
            g2.dispose();
        }

        @Override
        public Insets getBorderInsets(Component c) {
            return new Insets(padY, padX, padY, padX);
        }
    }

    public static JTextField field(String value, float px, boolean mono) {
        JTextField f = new JTextField(value) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = smooth(g);
                g2.setColor(getBackground());
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 12, 12));
                g2.dispose();
                super.paintComponent(g);
            }
        };
        f.setOpaque(false);
        f.setFont(mono ? mono(px) : font(px, false));
        f.setForeground(INK);
        f.setBackground(WHITE);
        f.setCaretColor(INK);
        f.setSelectionColor(TINT);
        f.setBorder(new FieldBorder(mono ? 10 : 12, 0));
        f.setPreferredSize(new Dimension(240, 38));
        repaintOnFocus(f);
        return f;
    }

    public static JTextArea area(String value) {
        JTextArea a = new JTextArea(value, 3, 30);
        a.setLineWrap(true);
        a.setWrapStyleWord(false);
        a.setFont(mono(13f));
        a.setForeground(INK);
        a.setCaretColor(INK);
        a.setSelectionColor(TINT);
        a.setBorder(new EmptyBorder(7, 8, 7, 8));
        // Tab moves the focus on (a link is one line; nobody types a tab into it)
        a.setFocusTraversalKeys(java.awt.KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null);
        a.setFocusTraversalKeys(java.awt.KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null);
        repaintOnFocus(a);
        return a;
    }

    /** The text area in a scroll pane that carries the field's border (a long link scrolls instead of being cut off). */
    public static javax.swing.JScrollPane scrolled(JTextArea a, int lines) {
        javax.swing.JScrollPane sp = new javax.swing.JScrollPane(a, javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER) {
            @Override
            public boolean isFocusOwner() {
                return a.isFocusOwner();
            }
        };
        sp.setBorder(new FieldBorder(3, 3));
        sp.setOpaque(false);
        sp.getViewport().setBackground(WHITE);
        sp.setPreferredSize(new Dimension(400, lines * a.getFontMetrics(a.getFont()).getHeight() + 20));
        a.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                sp.repaint();
            }

            @Override
            public void focusLost(FocusEvent e) {
                sp.repaint();
            }
        });
        return sp;
    }

    static void repaintOnFocus(JComponent c) {
        c.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                c.repaint();
            }

            @Override
            public void focusLost(FocusEvent e) {
                c.repaint();
            }
        });
    }

    // ── boxes ─────────────────────────────────────────────────────────────────────────────────────────────────────

    /** A rounded box around a column: the accent tint note, the warning box, the plain bordered result box. */
    public static class Box extends Column {
        final Color fill, border;

        public Box(Color fill, Color border, Insets pad, int gap) {
            super(gap, pad);
            this.fill = fill;
            this.border = border;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            if (fill != null) {
                g2.setColor(fill);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 16, 16));
            }
            if (border != null) {
                g2.setColor(border);
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, 16, 16));
            }
            g2.dispose();
        }
    }

    /** A mark beside a block of text, inside a box (the broken-link warning, the repair result). */
    public static Box markBox(Mark mark, Color fill, Color border, Component content) {
        Box b = new Box(fill, border, new Insets(12, 14, 12, 14), 0);
        Row r = new Row(10).alignTop();
        JComponent icon = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = smooth(g);
                paintMark(g2, mark, 0, 2, mark == Mark.WARN ? 18 : 16);
                g2.dispose();
            }
        };
        icon.setPreferredSize(new Dimension(mark == Mark.WARN ? 18 : 16, 20));
        r.add(icon);
        r.add(r.grow(content));
        b.add(r);
        return b;
    }

    /** The design's numbered step: an accent ring with the number, then the text. */
    public static Row numbered(int n, List<Run> runs) {
        Row r = new Row(10).alignTop();
        JComponent ring = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = smooth(g);
                g2.setColor(ACCENT);
                g2.setStroke(new BasicStroke(1.5f));
                g2.draw(new Ellipse2D.Float(0.75f, 0.75f, 20.5f, 20.5f));
                g2.setFont(font(12f, true));
                FontMetrics fm = g2.getFontMetrics();
                String s = String.valueOf(n);
                g2.drawString(s, (22 - fm.stringWidth(s)) / 2f, (22 - fm.getHeight()) / 2f + fm.getAscent());
                g2.dispose();
            }
        };
        ring.setPreferredSize(new Dimension(22, 22));
        r.add(ring);
        r.add(r.grow(new Text(runs, 14f, INK, false, 1.45f)));
        return r;
    }

    /** The progress bar: 8 px, a rounded track, the accent fill; indeterminate shows a sliding block. */
    public static class Bar extends JComponent {
        @Override
        public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null)
                accessibleContext = new AccessibleJComponent() {
                    @Override
                    public javax.accessibility.AccessibleRole getAccessibleRole() {
                        return javax.accessibility.AccessibleRole.PROGRESS_BAR;
                    }
                };
            return accessibleContext;
        }

        double value;
        boolean indeterminate;
        long t0 = System.nanoTime();
        javax.swing.Timer timer;

        public Bar() {
            setPreferredSize(new Dimension(300, 8));
            getAccessibleContext().setAccessibleName("Progress");
        }

        public void set(double v, boolean indet) {
            value = Math.max(0, Math.min(1, v));
            if (indet != indeterminate) {
                indeterminate = indet;
                if (indet && timer == null && !GraphicsEnvironment.isHeadless()) {
                    timer = new javax.swing.Timer(40, e -> repaint());
                    timer.start();
                } else if (!indet && timer != null) {
                    timer.stop();
                    timer = null;
                }
            }
            repaint();
        }

        public void stop() {
            if (timer != null) timer.stop();
            timer = null;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int w = getWidth(), h = getHeight();
            g2.setColor(TRACK);
            g2.fill(new RoundRectangle2D.Float(0, 0, w, h, h, h));
            g2.setColor(ACCENT);
            g2.clip(new RoundRectangle2D.Float(0, 0, w, h, h, h));
            if (indeterminate) {
                double phase = ((System.nanoTime() - t0) / 1e9 % 1.6) / 1.6;
                int bw = w / 4, x = (int) (-bw + phase * (w + bw));
                g2.fillRect(x, 0, bw, h);
            } else g2.fillRect(0, 0, (int) Math.round(w * value), h);
            g2.dispose();
        }
    }

    /** A player's face, drawn with nearest-neighbour scaling so its pixels stay square at any size or screen scale. */
    public static class Face extends JComponent {
        @Override
        public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null)
                accessibleContext = new AccessibleJComponent() {
                    @Override
                    public javax.accessibility.AccessibleRole getAccessibleRole() {
                        return javax.accessibility.AccessibleRole.ICON;
                    }
                };
            return accessibleContext;
        }

        Image img;
        final int size;

        public Face(int size) {
            this.size = size;
            setPreferredSize(new Dimension(size, size));
        }

        public void set(Image i) {
            img = i;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.clip(new RoundRectangle2D.Float(0, 0, size, size, 8, 8));
            if (img != null) g2.drawImage(img, 0, 0, size, size, null);
            else {
                g2.setColor(TRACK);
                g2.fillRect(0, 0, size, size);
            }
            g2.dispose();
        }
    }
}
