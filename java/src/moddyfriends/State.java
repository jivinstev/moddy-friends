package moddyfriends;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The state file, {@code .moddy-friends.json} in an instance's game folder: what this installer put there, so repair and
 * uninstall touch only that (moddy_friends/state.py). The same keys, the same checks and the same bytes
 * ({@code json.dumps(indent=2, sort_keys=True)} plus a newline), so the Python tool and this one read each other's.
 *
 * <pre>{"schema": 1, "tool": "moddy-friends", "role": "host" | "guest", "bundle", "mc", "neoforge", "host": {"name", "uuid"},
 *  "moddy": version | null, "worlds": [...], "profile": id | null,
 *  "files": [{"key", "name", "path": "mods/&lt;name&gt;", "url", "size", "sha256", "sha512"?, "ours": bool}],
 *  "replaced": [{"name", "sha256", "modids"}],
 *  "config": [{"path", "kind", "created", "sha256"}]}</pre>
 *
 * {@code config} (a host's): the settings files it wrote or changed ({@link Configs}). {@code mods} and
 * {@code mod_notes} (F12, retired) are read in a state file an older installer wrote, never written.
 */
public final class State {
    public static final String NAME = ".moddy-friends.json";
    public static final long SCHEMA = 1;
    static final Pattern JAR = Pattern.compile("[\\w.+-]+\\.jar", Pattern.UNICODE_CHARACTER_CLASS);
    static final Pattern REPLACED_JAR = Pattern.compile("[^/\\\\:]+\\.jar");

    private State() {}

    public static Path path(Path gameDir) {
        return gameDir.resolve(NAME);
    }

    /** The state file in {@code gameDir}, checked, or null when there is none. */
    public static Map<String, Object> read(Path gameDir) {
        Path p = path(gameDir);
        if (!Files.isRegularFile(p)) return null;
        Object o;
        try {
            o = Json.parse(Files2.readText(p));
        } catch (Json.JsonError | IOException e) {
            throw new Refuse.BadState(p + " is not readable JSON: move it away and run the installer again");
        }
        Map<String, Object> s = Json.map(o);
        if (s == null || !"moddy-friends".equals(s.get("tool"))) throw new Refuse.BadState(p + " was not written by this installer");
        if (!Long.valueOf(SCHEMA).equals(s.get("schema")))
            throw new Refuse.BadState(p + " is schema " + Bundle.pyRepr(s.get("schema")) + "; this installer reads " + SCHEMA
                    + " (a newer installer wrote it?)");
        List<Object> files = Json.list(s.get("files"));
        if (Json.truthy(s.get("files")) && files == null) throw new Refuse.BadState(p + ": `files` is not a list");
        if (files != null) for (Object f : files) checkFile(f, p);
        Object rep = s.get("replaced");
        if (rep != null) {
            List<Object> l = Json.list(rep);
            if (l == null) throw new Refuse.BadState(p + ": `replaced` is not a list");
            for (Object ro : l) {
                Map<String, Object> r = Json.map(ro);
                boolean ok = r != null && r.get("name") instanceof String && REPLACED_JAR.matcher((String) r.get("name")).matches()
                        && !".jar".equals(r.get("name")) && r.get("sha256") instanceof String
                        && Bundle.SHA256.matcher((String) r.get("sha256")).matches();
                if (!ok) throw new Refuse.BadState(p + ": a replaced-jar entry is not one this installer writes (" + clip(ro) + ")");
            }
        }
        Object cfg = s.get("config");
        if (cfg != null) {
            List<Object> l = Json.list(cfg);
            if (l == null) throw new Refuse.BadState(p + ": `config` is not a list");
            for (Object c : l)
                if (!Configs.checkEntry(c))
                    throw new Refuse.BadState(p + ": a settings entry is not one this installer writes (" + clip(c) + ")");
        }
        return s;
    }

    /** A file entry is trusted only as far as this checks: a jar name in mods/, a trusted provider's URL, a hash. */
    static void checkFile(Object fo, Path where) {
        Map<String, Object> f = Json.map(fo);
        boolean ok = f != null && f.get("name") instanceof String && JAR.matcher((String) f.get("name")).matches()
                && ("mods/" + f.get("name")).equals(f.get("path")) && f.get("sha256") instanceof String
                && Bundle.SHA256.matcher((String) f.get("sha256")).matches() && f.get("url") instanceof String;
        if (ok) {
            String url = (String) f.get("url");
            Matcher m = Bundle.GITHUB_URL.matcher(url);
            ok = Bundle.MODRINTH_URL.matcher(url).matches()
                    || (m.matches() && (Bundle.TRUSTED_REPOS.contains(m.group(1)) || Bundle.FRIENDS_REPO.equals(m.group(1))));
        }
        if (ok && f.containsKey("sha512"))
            ok = f.get("sha512") instanceof String && Bundle.SHA512.matcher((String) f.get("sha512")).matches();
        if (!ok) throw new Refuse.BadState(where + ": a file entry is not one this installer writes (" + clip(fo) + ")");
    }

    static String clip(Object o) {
        String s = String.valueOf(o);
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    /** The state file's exact bytes for {@code s}. */
    public static String serialize(Map<String, Object> s) {
        Map<String, Object> out = new LinkedHashMap<>(s);
        out.put("schema", SCHEMA);
        out.put("tool", "moddy-friends");
        return Json.pretty(out) + "\n";
    }

    public static void write(Path gameDir, Map<String, Object> s) throws IOException {
        Path p = path(gameDir);
        Files.createDirectories(gameDir);
        Files2.writeAtomic(p, serialize(s).getBytes(StandardCharsets.UTF_8));
    }
}
