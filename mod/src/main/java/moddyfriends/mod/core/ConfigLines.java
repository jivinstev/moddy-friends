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
 *   <li>{@link #ampEndpoint}: AutoModpack's {@code automodpack/server.conf} ({@code key: value}): the address and port
 *       guests reach its modpack host at, the e4all session's domain.</li>
 * </ul>
 * A key that is missing is added at the end; a key that is already right is left alone (the result is then
 * identical, so a caller can skip the write).
 */
public final class ConfigLines {
    private ConfigLines() {}

    /** e4all.toml with Online Mode kept on and the welcome message off. */
    public static String e4allLock(String text) {
        Map<String, String> want = new LinkedHashMap<>();
        want.put("offlineMode", "false");
        want.put("welcomeShown", "true");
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
