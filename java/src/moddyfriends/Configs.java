package moddyfriends;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The settings the host's install writes into its instance (F14, F17), besides the jars (moddy_friends/configs.py, the
 * same rules, words and bytes):
 *
 * <ul>
 * <li>{@code config/e4all/e4all.toml}: {@code offlineMode = false} (Online Mode on) and {@code welcomeShown = true}.
 * Only those two keys are ours: every other line of a file that is already there stays as it is.
 * <li>{@code automodpack/server.conf}: what AutoModpack sends friends. Written only when the instance has none:
 * AutoModpack's factory pack with {@code auto-exclude-server-side-mods: DISABLED}, so every jar in the host's mods/
 * (e4all and Simple Voice Chat included) reaches the friends, except the ones each friend's own install already has
 * ({@link #excludeGlobs}): Moddy Friends, Moddy and every Moddy World (F29: a jar the pack carries that Modrinth and
 * CurseForge do not know puts AutoModpack's red "not found" screen in front of every friend). A file already there is
 * the host's: only those exclusions are added ({@link #ampExclude}).
 * <li>{@code automodpack/client.conf} (host and friend): {@code pinned-mod-ids} with Moddy Friends, Moddy and every
 * Moddy World ({@link #pinIds}), so AutoModpack keeps each player's own copy in mods/ and loads it (it moves out every
 * jar its pack does not carry unless its mod id is pinned, and a pinned live jar wins over the pack's copy).
 * AutoModpack reads it before any mod runs, so it is written before the first launch. A file already there gets only
 * the ids, in its one-line list ({@link #ampPin}).
 * </ul>
 *
 * The state file records each under {@code config}: {"path", "kind": "keys" | "file" | "pin", "created", "sha256"}.
 * A file this installer made and that nothing else has changed since is re-recorded with its new sha256 when a run
 * adds an id or a glob to it (an install from before F29), so uninstall still recognises it.
 */
public final class Configs {
    public static final String E4ALL = "config/e4all/e4all.toml";
    public static final String[][] E4ALL_KEYS = {{"offlineMode", "false"}, {"welcomeShown", "true"}};
    public static final String E4ALL_NEW =
            "# Moddy: Play with Friends keeps these two: Online Mode on (only real Minecraft accounts can join) and no\n"
            + "# welcome message. e4all adds its other settings when it starts.\n"
            + "offlineMode = false\n"
            + "welcomeShown = true\n";
    public static final String AMP = "automodpack/server.conf";
    /** The Moddy Friends mod: every friend has it, so never in the pack. */
    public static final String OWN_JAR = "mods/moddyfriends*.jar";
    /** Its mod id: pinned, so AutoModpack's first install keeps the jar. */
    public static final String OWN_ID = "moddyfriends";
    /** Moddy's mod id (its jars are moddingfromamod-&lt;version&gt;+mc&lt;mc&gt;.jar, Bundle's solo check). */
    public static final String MODDY_ID = "moddingfromamod";

    /**
     * The mod ids of Moddy and of every Moddy World a bundle can install (F29): {@code moddingfromamod}, and
     * {@code moddy<world>} for each world of {@link Invite#WORLDS}, the list a bundle's worlds are checked against;
     * Bundle holds each world's jar to that name ({@code moddy<world>-<version>+mc<mc>.jar}). Each player's own install
     * has these, at the versions their own bundle pins, so the host's copies never go through AutoModpack.
     */
    public static List<String> sharedIds() {
        List<String> out = new ArrayList<>(List.of(MODDY_ID));
        for (String w : Invite.WORLDS) out.add("moddy" + w);
        return out;
    }

    /** What the host's server.conf leaves out of the pack: Moddy Friends, then {@code mods/<id>-*.jar} for each of {@link #sharedIds}. */
    public static List<String> excludeGlobs() {
        List<String> out = new ArrayList<>(List.of(OWN_JAR));
        for (String id : sharedIds()) out.add("mods/" + id + "-*.jar");
        return out;
    }

    /** What every player's client.conf pins: Moddy Friends, then {@link #sharedIds}. */
    public static List<String> pinIds() {
        List<String> out = new ArrayList<>(List.of(OWN_ID));
        out.addAll(sharedIds());
        return out;
    }

    static String quoted(List<String> xs) {
        List<String> q = new ArrayList<>();
        for (String x : xs) q.add("\"" + x + "\"");
        return String.join(", ", q);
    }

    public static final String AMP_NEW =
            "# Written by Moddy: Play with Friends: AutoModpack's own factory pack, with two changes. Every jar in this game's mods\n"
            + "# folder goes to your friends (auto-exclude-server-side-mods: DISABLED): this game is a client, so each of them runs on\n"
            + "# one, and e4all and Simple Voice Chat must reach them. Moddy Friends, Moddy and Moddy Worlds stay out (exclude): every\n"
            + "# friend has their own, from their own install.\n"
            + "# AutoModpack fills in every other setting with its defaults when it starts.\n"
            + "modpack {\n"
            + "  name: \"\"\n"
            + "  General {\n"
            + "    main {\n"
            + "      description: \"Core modpack files\"\n"
            + "      selection: REQUIRED\n"
            + "      auto-exclude-server-side-mods: DISABLED\n"
            + "      from-server: [\"mods/*.jar\", \"kubejs/**\", \"emotes/*\"]\n"
            + "      exclude: [\"**/.*\", \"**/.*/**\", \"**/*.{tmp,disabled,bak}\", \"kubejs/server_scripts/**\", " + quoted(excludeGlobs()) + "]\n"
            + "      editable: [\"options.txt\", \"config/**\"]\n"
            + "    }\n"
            + "  }\n"
            + "}\n";
    public static final String AMP_CLIENT = "automodpack/client.conf";
    public static final String AMP_CLIENT_NEW = "pinned-mod-ids: [" + String.join(", ", pinIds()) + "]\n";
    public static final List<String> PATHS = List.of(E4ALL, AMP, AMP_CLIENT);
    static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private Configs() {}

    static String kind(String path) {
        return E4ALL.equals(path) ? "keys" : AMP.equals(path) ? "file" : AMP_CLIENT.equals(path) ? "pin" : null;
    }

    /**
     * {@code text} (a TOML file) with each top-level {@code key = value} of {@code keys} saying our value: a line that
     * says something else is replaced (keeping its line ending), a missing key is added at the top; every other line
     * is kept byte for byte.
     */
    public static String setKeys(String text, String[][] keys) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.split("\n", -1);
        Set<String> found = new HashSet<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean cr = line.endsWith("\r");
            String bare = cr ? line.substring(0, line.length() - 1) : line;
            if (bare.strip().startsWith("[")) break;                     // past the top-level keys
            for (String[] kv : keys) {
                Matcher m = Pattern.compile("\\s*" + Pattern.quote(kv[0]) + "\\s*=\\s*([^#]*?)\\s*(#.*)?").matcher(bare);
                if (m.matches()) {
                    found.add(kv[0]);
                    if (!m.group(1).equals(kv[1])) lines[i] = kv[0] + " = " + kv[1] + (cr ? "\r" : "");
                }
            }
        }
        String out = String.join("\n", lines);                          // each line kept its own "\r"
        List<String> missing = new ArrayList<>();
        for (String[] kv : keys) if (!found.contains(kv[0])) missing.add(kv[0] + " = " + kv[1]);
        if (!missing.isEmpty()) out = String.join(nl, missing) + nl + out;
        return out;
    }

    /**
     * {@code text} (AutoModpack's server.conf) with each of {@code globs} in every one-line {@code exclude: [...]} list;
     * a glob already there, quoted or not, is not added again, and nothing else changes. Returns the same string when
     * nothing needed adding, and null when there is no one-line exclude list (configs.py {@code amp_exclude}, byte for
     * byte).
     */
    public static String ampExclude(String text, List<String> globs) {
        String[] lines = text.split("\n", -1);
        boolean found = false, changed = false;
        Pattern list = Pattern.compile("(\\s*exclude\\s*[:=]?\\s*\\[)(.*)(\\]\\s*)");
        for (int i = 0; i < lines.length; i++) {
            boolean cr = lines[i].endsWith("\r");
            String bare = cr ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
            Matcher m = list.matcher(bare);
            if (!m.matches()) continue;
            found = true;
            String inner = m.group(2);
            for (String g : globs) {
                if (Pattern.compile("(?:^|,)\\s*\"?" + Pattern.quote(g) + "\"?\\s*(?:,|$)").matcher(inner).find()) continue;
                inner = inner.strip().isEmpty() ? "\"" + g + "\"" : inner.stripTrailing() + ", \"" + g + "\"";
                changed = true;
            }
            lines[i] = m.group(1) + inner + m.group(3) + (cr ? "\r" : "");
        }
        if (!found) return null;
        return changed ? String.join("\n", lines) : text;
    }

    /**
     * {@code text} (AutoModpack's client.conf) with {@code id} in its one-line {@code pinned-mod-ids: [...]} list, or
     * the key added at the end when the file has none; nothing else changes. Returns the same string when nothing
     * needed adding, and null when the list spans several lines (configs.py {@code amp_pin}, byte for byte).
     */
    public static String ampPin(String text, String id) {
        if (text == null || text.isEmpty()) return "pinned-mod-ids: [" + id + "]\n";
        String[] lines = text.split("\n", -1);
        boolean found = false, changed = false;
        Pattern list = Pattern.compile("(\\s*pinned-mod-ids\\s*[:=]?\\s*\\[)(.*)(\\]\\s*)");
        Pattern key = Pattern.compile("\\s*pinned-mod-ids\\s*[:=\\[].*");
        Pattern has = Pattern.compile("(?:^|,)\\s*\"?" + Pattern.quote(id) + "\"?\\s*(?:,|$)");
        for (int i = 0; i < lines.length; i++) {
            boolean cr = lines[i].endsWith("\r");
            String bare = cr ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
            Matcher m = list.matcher(bare);
            if (!m.matches()) {
                if (key.matcher(bare).matches()) return null;           // a list over several lines
                continue;
            }
            found = true;
            String inner = m.group(2);
            if (has.matcher(inner).find()) continue;
            inner = inner.strip().isEmpty() ? id : inner.stripTrailing() + ", " + id;
            lines[i] = m.group(1) + inner + m.group(3) + (cr ? "\r" : "");
            changed = true;
        }
        if (found) return changed ? String.join("\n", lines) : text;
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        return text + (text.endsWith("\n") ? "" : nl) + "pinned-mod-ids: [" + id + "]" + nl;
    }

    /** {@link #ampPin} for each of {@code ids} in turn: the same string when every id was there, null as ampPin. */
    public static String ampPinAll(String text, List<String> ids) {
        String out = text;
        for (String id : ids) {
            out = ampPin(out, id);
            if (out == null) return null;
        }
        return out;
    }

    static boolean pinNeedsFix(String text) {
        String n = ampPinAll(text, pinIds());
        return n != null && !n.equals(text);
    }

    /** True when server.conf can take the exclusions ({@link #excludeGlobs}) and lacks one. */
    static boolean ampNeedsFix(String text) {
        String n = ampExclude(text, excludeGlobs());
        return n != null && !n.equals(text);
    }

    static String sha256(String text) {
        return Files2.hash(text.getBytes(StandardCharsets.UTF_8), "sha256");
    }

    /**
     * {@code rec} with the sha256 of {@code after} when it is a file this installer made and {@code before} is still
     * byte for byte what it recorded (so uninstall still knows it as ours); else {@code rec} as it is.
     */
    static Map<String, Object> rehash(Map<String, Object> rec, String before, String after) {
        if (rec == null || !Boolean.TRUE.equals(rec.get("created")) || !(rec.get("sha256") instanceof String)
                || before == null || after == null || !rec.get("sha256").equals(sha256(before))) return rec;
        Map<String, Object> n = new LinkedHashMap<>(rec);
        n.put("sha256", sha256(after));
        return n;
    }

    public static boolean keysOk(String text, String[][] keys) {
        return setKeys(text, keys).equals(text);
    }

    /** The file as UTF-8 text, or null when it is not UTF-8. */
    static String readText(Path p) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(p))).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    static void write(Path p, String text) throws IOException {
        Files.createDirectories(p.getParent());
        Files2.writeAtomic(p, text.getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, Object> entry(String path, boolean created, Object sha256) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("path", path);
        e.put("kind", kind(path));
        e.put("created", created);
        e.put("sha256", sha256);
        return e;
    }

    /** Writes the host's settings into {@code game}. -> the state file's {@code config} list. */
    public static List<Object> applyHost(Path game, Feedback fb, Map<String, Object> prev) throws IOException {
        Map<String, Map<String, Object>> was = new LinkedHashMap<>();
        List<Object> old = prev == null ? null : Json.list(prev.get("config"));
        for (Object o : old == null ? List.of() : old) was.put((String) Json.map(o).get("path"), Json.map(o));
        List<Object> out = new ArrayList<>();
        Path p = game.resolve(E4ALL);
        Map<String, Object> w = was.getOrDefault(E4ALL, Map.of());
        boolean created = Boolean.TRUE.equals(w.get("created"));
        if (Files.isRegularFile(p)) {
            String text = readText(p);
            if (text == null) {
                fb.log("NOTE: " + E4ALL + " is not UTF-8 text: left as it is (Online Mode stays as e4all has it)");
                out.add(entry(E4ALL, created, null));
            } else {
                String n = setKeys(text, E4ALL_KEYS);
                if (!n.equals(text)) {
                    write(p, n);
                    fb.log("  " + E4ALL + ": Online Mode on, no welcome message");
                }
                out.add(entry(E4ALL, created, created ? w.get("sha256") : null));
            }
        } else {
            write(p, E4ALL_NEW);
            fb.log("  " + E4ALL + ": Online Mode on, no welcome message");
            out.add(entry(E4ALL, true, Files2.hash(E4ALL_NEW.getBytes(StandardCharsets.UTF_8), "sha256")));
        }
        p = game.resolve(AMP);
        if (Files.isRegularFile(p)) {
            Map<String, Object> rec = was.get(AMP);
            String text = readText(p);
            String n = text == null ? null : ampExclude(text, excludeGlobs());
            if (n != null && !n.equals(text)) {
                write(p, n);
                rec = rehash(rec, text, n);
                fb.log("  " + AMP + ": Moddy Friends, Moddy and Moddy Worlds left out of your friends' pack (each friend has their own); "
                        + "your other settings are kept");
            } else if (n == null) {
                fb.log("NOTE: " + AMP + " has no one-line exclude list: AutoModpack's settings are left as you have them, "
                        + "and your friends' pack may carry Moddy Friends, Moddy and Moddy Worlds (AutoModpack then warns them they are not on Modrinth)");
            } else if (rec == null || !Boolean.TRUE.equals(rec.get("created")))
                fb.log("NOTE: " + AMP + " is already there: AutoModpack's settings are left as you have them");
            out.add(rec != null ? rec : entry(AMP, false, null));
        } else {
            write(p, AMP_NEW);
            fb.log("  " + AMP + ": AutoModpack sends your friends every mod in your mods folder but Moddy Friends, Moddy and Moddy Worlds (they have their own)");
            out.add(entry(AMP, true, Files2.hash(AMP_NEW.getBytes(StandardCharsets.UTF_8), "sha256")));
        }
        out.add(applyPlayer(game, fb, prev));
        return out;
    }

    /** Pins Moddy Friends, Moddy and Moddy Worlds in AutoModpack's client.conf (host and friend alike). -> its state file {@code config} entry. */
    public static Map<String, Object> applyPlayer(Path game, Feedback fb, Map<String, Object> prev) throws IOException {
        Map<String, Object> rec = null;
        for (Map<String, Object> c : entries(prev)) if (AMP_CLIENT.equals(c.get("path"))) rec = c;
        Path p = game.resolve(AMP_CLIENT);
        if (Files.isRegularFile(p)) {
            String text = readText(p);
            String n = text == null ? null : ampPinAll(text, pinIds());
            if (n == null) {
                fb.log("NOTE: " + AMP_CLIENT + " has no one-line pinned-mod-ids list: left as you have it, and AutoModpack may move "
                        + "Moddy Friends, Moddy and Moddy Worlds out of mods/ the first time it installs a friend's pack (repair puts them back)");
            } else if (!n.equals(text)) {
                write(p, n);
                rec = rehash(rec, text, n);
                fb.log("  " + AMP_CLIENT + ": AutoModpack keeps Moddy Friends, Moddy and Moddy Worlds in your mods folder; your other settings are kept");
            }
            return rec != null ? rec : entry(AMP_CLIENT, false, null);
        }
        write(p, AMP_CLIENT_NEW);
        fb.log("  " + AMP_CLIENT + ": AutoModpack keeps Moddy Friends, Moddy and Moddy Worlds in your mods folder");
        return entry(AMP_CLIENT, true, Files2.hash(AMP_CLIENT_NEW.getBytes(StandardCharsets.UTF_8), "sha256"));
    }

    static List<Map<String, Object>> entries(Map<String, Object> st) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<Object> l = st == null ? null : Json.list(st.get("config"));
        for (Object o : l == null ? List.of() : l) out.add(Json.map(o));
        return out;
    }

    /** The recorded settings repair would put back: our e4all keys (or the file), a file this installer made that is gone. */
    public static List<String> toFix(Path game, Map<String, Object> st) throws IOException {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> c : entries(st)) {
            String path = (String) c.get("path");
            Path p = game.resolve(path);
            if ("keys".equals(c.get("kind"))) {
                boolean is = Files.isRegularFile(p);
                String text = is ? readText(p) : "";
                if (text != null && !(is && keysOk(text, E4ALL_KEYS))) out.add(path);
            } else if (Boolean.TRUE.equals(c.get("created")) && !Files2.exists(p)) out.add(path);
            else if (AMP.equals(path) && Files.isRegularFile(p)) {
                String text = readText(p);
                if (text != null && ampNeedsFix(text)) out.add(path);
            } else if (AMP_CLIENT.equals(path) && Files.isRegularFile(p)) {
                String text = readText(p);
                if (text != null && pinNeedsFix(text)) out.add(path);
            }
        }
        return out;
    }

    /**
     * Puts back what {@link #toFix} lists. -> the state file's {@code config} list when an entry's recorded sha256 moved
     * with it ({@link #rehash}: a file of ours that gained an id or a glob), else null (nothing to write).
     */
    public static List<Object> repair(Path game, Map<String, Object> st, Feedback fb) throws IOException {
        List<String> todo = toFix(game, st);
        List<Object> out = new ArrayList<>();
        boolean moved = false;
        for (Map<String, Object> c : entries(st)) {
            String path = (String) c.get("path");
            Map<String, Object> rec = c;
            if (todo.contains(path)) {
                Path p = game.resolve(path);
                String before = Files.isRegularFile(p) ? readText(p) : null;
                String after;
                if (path.equals(E4ALL)) after = before != null ? setKeys(before, E4ALL_KEYS) : E4ALL_NEW;
                else if (path.equals(AMP)) after = before != null ? ampExclude(before, excludeGlobs()) : AMP_NEW;
                else after = before != null ? ampPinAll(before, pinIds()) : AMP_CLIENT_NEW;
                write(p, after);
                if (before == null && Boolean.TRUE.equals(c.get("created")) && !path.equals(E4ALL)) {
                    rec = new LinkedHashMap<>(c);                  // our own file, written afresh: today's bytes
                    rec.put("sha256", sha256(after));
                } else rec = rehash(c, before, after);
                moved |= rec != c;
                fb.log("  put back " + path);
            }
            out.add(rec);
        }
        return moved ? out : null;
    }

    /** Deletes each file this installer made that is still byte for byte what it wrote; leaves everything else. */
    public static void uninstall(Path game, Map<String, Object> st, Feedback fb) throws IOException {
        for (Map<String, Object> c : entries(st)) {
            Path p = game.resolve((String) c.get("path"));
            if (Boolean.TRUE.equals(c.get("created")) && c.get("sha256") instanceof String && Files.isRegularFile(p)
                    && Files2.hashFile(p, "sha256").equals(c.get("sha256"))) {
                Files.delete(p);
                fb.log("  removed " + c.get("path") + " (nothing had changed it)");
            }
        }
    }

    /** A {@code config} entry is trusted only as far as this checks: one of the three paths, its kind, a hash or null. */
    public static boolean checkEntry(Object o) {
        Map<String, Object> c = Json.map(o);
        if (c == null || !(c.get("path") instanceof String) || !PATHS.contains(c.get("path"))) return false;
        Object sha = c.get("sha256");
        return kind((String) c.get("path")).equals(c.get("kind")) && c.get("created") instanceof Boolean
                && (sha == null || (sha instanceof String && SHA256.matcher((String) sha).matches()));
    }
}
