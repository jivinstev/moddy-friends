package moddyfriends.mod.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sets top-level keys in another mod's own config file by editing only those keys' lines, leaving every other line
 * (comments, other keys, sections) as it was. Minecraft-free.
 *
 * <ul>
 *   <li>{@link #e4allLock}: e4all's {@code config/e4all/e4all.toml} (TOML, {@code key = value}): Online Mode on
 *       ({@code offlineMode = false}, F14) and the first-hosting Discord message already shown
 *       ({@code welcomeShown = true}).</li>
 *   <li>{@link #ampExclude}: the same file's {@code exclude} lists: paths AutoModpack leaves out of the pack.</li>
 *   <li>{@link #ampEndpoint}: AutoModpack's {@code automodpack/server.conf} ({@code key: value}): the address and port
 *       guests reach its modpack host at, the e4all session's domain.</li>
 * </ul>
 * A key that is missing is added at the end; a key that is already right is left alone (the result is then
 * identical, so a caller can skip the write).
 */
public final class ConfigLines {
    private ConfigLines() {}

    /**
     * e4all's Dialtone (its peer-to-peer link, which also carries Simple Voice Chat) as a player and as a host, and its
     * voice negotiation: kept on, because e4all routes voice through Dialtone only when the game connection itself is
     * a Dialtone one; over its plain relay a friend's voice is dead. e4all's defaults are all three on.
     */
    public static final java.util.List<String> VOICE_KEYS = java.util.List.of("dialtonePlayerEnabled", "dialtoneHostEnabled", "voiceP2PEnabled");

    /** The jar of this mod in a host's mods folder, which AutoModpack must leave out of the pack (every friend has it). */
    public static final String OWN_JAR_GLOB = "mods/moddyfriends*.jar";

    /** e4all.toml with Online Mode kept on, the welcome message off, and Dialtone and its voice on. */
    public static String e4allLock(String text) {
        Map<String, String> want = new LinkedHashMap<>();
        want.put("offlineMode", "false");
        want.put("welcomeShown", "true");
        for (String k : VOICE_KEYS) want.put(k, "true");
        return set(text == null ? "" : text, want, " = ");
    }

    /** server.conf pointing guests at HOST:PORT (HOST quoted, as AutoModpack writes it). */
    public static String ampEndpoint(String text, String host, int port) {
        if (host == null || !host.matches("[A-Za-z0-9.-]{1,253}")) throw new IllegalArgumentException("not a host name");
        Map<String, String> want = new LinkedHashMap<>();
        want.put("advertised-endpoint-host", "\"" + host + "\"");
        want.put("advertised-endpoint-port", Integer.toString(port));
        return set(text, want, ": ");
    }

    /**
     * server.conf with each of {@code globs} in every group's one-line {@code exclude: [...]} list (AutoModpack writes
     * each list on one line). A glob already there is not added again; nothing else on the line or in the file changes.
     * Returns the same string when nothing needed adding, and null when the file has no one-line exclude list to add
     * to (then the caller changes nothing). moddy_friends/configs.py {@code amp_exclude} is the same, byte for byte.
     */
    public static String ampExclude(String text, java.util.List<String> globs) {
        if (text == null) return null;
        String[] lines = text.split("\n", -1);
        boolean found = false, changed = false;
        Pattern list = Pattern.compile("(\\s*exclude\\s*[:=]?\\s*\\[)(.*)(\\]\\s*)");
        for (int k = 0; k < lines.length; k++) {
            String line = lines[k];
            boolean cr = line.endsWith("\r");
            String bare = cr ? line.substring(0, line.length() - 1) : line;
            Matcher m = list.matcher(bare);
            if (!m.matches()) continue;
            found = true;
            String inner = m.group(2);
            for (String g : globs) {
                if (Pattern.compile("(?:^|,)\\s*\"?" + Pattern.quote(g) + "\"?\\s*(?:,|$)").matcher(inner).find()) continue;
                inner = inner.strip().isEmpty() ? "\"" + g + "\"" : inner.stripTrailing() + ", \"" + g + "\"";
                changed = true;
            }
            lines[k] = m.group(1) + inner + m.group(3) + (cr ? "\r" : "");
        }
        if (!found) return null;
        return changed ? String.join("\n", lines) : text;
    }

    /** This mod's id, which a friend's AutoModpack keeps loading from the game's own mods folder (pinned-mod-ids). */
    public static final String OWN_MOD_ID = "moddyfriends";

    /** Moddy's mod id. */
    public static final String MODDY_ID = "moddingfromamod";

    /**
     * Which mods of this game are Moddy or a Moddy World (F29), from each loaded mod's id and the mod ids it declares
     * dependencies on: {@code moddingfromamod} always (a glob or a pin for a jar that is not there does nothing), then,
     * sorted, every other mod whose id starts with {@code moddy} and that depends on Moddy. The installer installs
     * exactly these on every player's game, each at the version that player's own bundle pins, and it holds every
     * World's jar to its id ({@code moddy<world>-<version>+mc<mc>.jar}); this mod cannot read the bundle, so it reads
     * the same names off what is loaded, which also covers a World added after this mod was built. A mod that merely
     * builds on Moddy under another id is not installed by the installer, so it keeps reaching friends through the pack.
     */
    public static java.util.List<String> moddyMods(java.util.Map<String, ? extends java.util.Collection<String>> dependsOn) {
        java.util.TreeSet<String> worlds = new java.util.TreeSet<>();
        for (java.util.Map.Entry<String, ? extends java.util.Collection<String>> e : dependsOn.entrySet()) {
            String id = e.getKey();
            if (id != null && id.startsWith("moddy") && !id.equals(OWN_MOD_ID) && e.getValue() != null
                    && e.getValue().contains(MODDY_ID)) worlds.add(id);
        }
        java.util.List<String> out = new java.util.ArrayList<>(java.util.List.of(MODDY_ID));
        out.addAll(worlds);
        return out;
    }

    /** What a host's server.conf leaves out of the pack: this mod's jar, then {@code mods/<id>-*.jar} per {@code moddy} id. */
    public static java.util.List<String> excludeGlobs(java.util.List<String> moddy) {
        java.util.List<String> out = new java.util.ArrayList<>(java.util.List.of(OWN_JAR_GLOB));
        for (String id : moddy) out.add("mods/" + id + "-*.jar");
        return out;
    }

    /** What every player's client.conf pins: this mod, then each {@code moddy} id. */
    public static java.util.List<String> pinIds(java.util.List<String> moddy) {
        java.util.List<String> out = new java.util.ArrayList<>(java.util.List.of(OWN_MOD_ID));
        out.addAll(moddy);
        return out;
    }

    /** {@link #ampPin} for each of {@code ids} in turn: the same string when every id was there, null as ampPin. */
    public static String ampPinAll(String text, java.util.List<String> ids) {
        String out = text;
        for (String id : ids) {
            out = ampPin(out, id);
            if (out == null) return null;
        }
        return out;
    }

    /**
     * AutoModpack's client.conf with {@code id} in its one-line {@code pinned-mod-ids: [...]} list: AutoModpack then
     * leaves that mod's jar in the game's own mods folder (a first sync otherwise moves every jar the pack does not
     * carry out of it). An id already there, quoted or not, is not added again; nothing else changes. No list at all:
     * the key is added at the end (AutoModpack fills in every other setting with its default). Returns the same string
     * when nothing needed adding, and null when the list spans several lines (then the caller changes nothing).
     * moddy_friends/configs.py {@code amp_pin} is the same, byte for byte.
     */
    public static String ampPin(String text, String id) {
        if (text == null || text.isEmpty()) return "pinned-mod-ids: [" + id + "]\n";
        String[] lines = text.split("\n", -1);
        boolean found = false, changed = false;
        Pattern list = Pattern.compile("(\\s*pinned-mod-ids\\s*[:=]?\\s*\\[)(.*)(\\]\\s*)");
        Pattern key = Pattern.compile("\\s*pinned-mod-ids\\s*[:=\\[].*");
        for (int k = 0; k < lines.length; k++) {
            String line = lines[k];
            boolean cr = line.endsWith("\r");
            String bare = cr ? line.substring(0, line.length() - 1) : line;
            Matcher m = list.matcher(bare);
            if (!m.matches()) {
                if (key.matcher(bare).matches()) return null;           // a list over several lines: left alone
                continue;
            }
            found = true;
            String inner = m.group(2);
            if (Pattern.compile("(?:^|,)\\s*\"?" + Pattern.quote(id) + "\"?\\s*(?:,|$)").matcher(inner).find()) continue;
            inner = inner.strip().isEmpty() ? id : inner.stripTrailing() + ", " + id;
            lines[k] = m.group(1) + inner + m.group(3) + (cr ? "\r" : "");
            changed = true;
        }
        if (found) return changed ? String.join("\n", lines) : text;
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        return text + (text.endsWith("\n") ? "" : nl) + "pinned-mod-ids: [" + id + "]" + nl;
    }

    /** The value of a top-level key (unquoted), or null. */
    public static String get(String text, String key) {
        Matcher m = keyLine(key).matcher(text == null ? "" : text);
        if (!m.find()) return null;
        String v = m.group(2).trim();
        int hash = v.indexOf(" #");
        if (hash >= 0 && !v.startsWith("\"")) v = v.substring(0, hash).trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
        return v;
    }

    private static Pattern keyLine(String key) {
        return Pattern.compile("(?m)^(" + Pattern.quote(key) + ")\\s*[=:]\\s*(.*?)\\s*$");
    }

    static String set(String text, Map<String, String> want, String sep) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        boolean endsWithNl = text.isEmpty() || text.endsWith("\n");
        if (endsWithNl && !lines.isEmpty()) lines.remove(lines.size() - 1);
        boolean changed = false;
        for (Map.Entry<String, String> e : want.entrySet()) {
            Pattern p = Pattern.compile("^" + Pattern.quote(e.getKey()) + "(\\s*[=:]\\s*)(.*?)(\\s*)$");
            boolean found = false;
            for (int k = 0; k < lines.size(); k++) {
                Matcher m = p.matcher(lines.get(k));
                if (!m.matches()) continue;
                found = true;
                if (!m.group(2).equals(e.getValue())) {
                    lines.set(k, e.getKey() + m.group(1) + e.getValue());
                    changed = true;
                }
            }
            if (!found) {
                lines.add(e.getKey() + sep + e.getValue());
                changed = true;
            }
        }
        if (!changed) return text;
        return String.join(nl, lines) + (endsWithNl || !lines.isEmpty() ? nl : "");
    }
}
