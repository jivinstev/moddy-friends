package moddyfriends;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The friends list: who may join the games this computer user hosts (F15; moddy_friends/friendlist.py). One file per
 * computer user, shared by this installer, the Python one and the Moddy Friends mod:
 *
 * <pre>
 * Windows  %APPDATA%\moddy-friends\friends.json
 * macOS    ~/Library/Application Support/moddy-friends/friends.json
 * Linux    $XDG_DATA_HOME/moddy-friends/friends.json   (default ~/.local/share/moddy-friends/friends.json)
 *
 * {"schema": 1, "friends": [{"uuid": "&lt;32 lowercase hex&gt;", "name": "&lt;Java name&gt;", "added": "YYYY-MM-DDTHH:MM:SSZ"}]}
 * </pre>
 *
 * The same rules, words and bytes as the Python tool: {@code uuid} is who the friend is, {@code name} is for display;
 * at most 200, no uuid twice; unknown keys kept. A change is made to the file as it is on disk then (re-read, changed
 * by uuid) and written atomically. A file that does not parse, is another schema or breaks a rule is never overwritten.
 */
public final class FriendList {
    public static final long SCHEMA = 1;
    public static final int MAX = 200;
    static final Pattern ADDED_RE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z");

    private FriendList() {}

    /** The friends file cannot be read or written; it is left as it is. */
    public static final class BadFriends extends Refuse {
        public BadFriends(String msg) {
            super(msg);
        }
    }

    /** This computer user's friends file. */
    public static Path defaultPath() {
        String plat = Files2.isWindows() ? "win32" : Files2.isMac() ? "darwin" : "linux";
        return defaultPath(System.getenv(), plat, Path.of(System.getProperty("user.home")));
    }

    /** The friends file for {@code platform} (Python's sys.platform: "win32", "darwin", "linux"). */
    public static Path defaultPath(Map<String, String> env, String platform, Path home) {
        Path base;
        if (platform.startsWith("win")) {
            String a = env.get("APPDATA");
            base = a != null && !a.isEmpty() ? Path.of(a) : home.resolve("AppData").resolve("Roaming");
        } else if (platform.equals("darwin")) {
            base = home.resolve("Library").resolve("Application Support");
        } else {
            String x = env.getOrDefault("XDG_DATA_HOME", "");
            // judged as a POSIX path whatever the host OS (Path.of("/x").isAbsolute() is false on Windows)
            base = x.startsWith("/") ? Path.of(x) : home.resolve(".local").resolve("share");
        }
        return base.resolve("moddy-friends").resolve("friends.json");
    }

    public static Map<String, Object> empty() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("schema", SCHEMA);
        d.put("friends", new ArrayList<>());
        return d;
    }

    static String clip(Object o) {
        String s = Json.oneLine(o);
        return s.length() <= 120 ? s : s.substring(0, 120);
    }

    private static boolean full(Pattern p, Object s) {
        return s instanceof String && p.matcher((String) s).matches();
    }

    /** Refuses a document that is not a friends list this installer may rewrite. -> doc. */
    public static Map<String, Object> check(Object o, Object where) {
        Map<String, Object> doc = Json.map(o);
        if (doc == null) throw new BadFriends(where + " is not a friends list (not a JSON object): it was left as it is");
        if (!Long.valueOf(SCHEMA).equals(doc.get("schema")))
            throw new BadFriends(where + " is schema " + Json.oneLine(doc.get("schema")) + "; this installer reads " + SCHEMA
                    + " (a newer Moddy Friends wrote it?): it was left as it is");
        List<Object> fl = Json.list(doc.get("friends"));
        if (fl == null) throw new BadFriends(where + ": `friends` is not a list: the file was left as it is");
        if (fl.size() > MAX)
            throw new BadFriends(where + " lists " + fl.size() + " friends, more than " + MAX + ": the file was left as it is");
        Set<String> seen = new HashSet<>();
        for (Object eo : fl) {
            Map<String, Object> e = Json.map(eo);
            boolean ok = e != null && full(Invite.UUID_RE, e.get("uuid")) && full(Invite.NAME_RE, e.get("name"))
                    && full(ADDED_RE, e.get("added"));
            if (!ok)
                throw new BadFriends(where + ": a friend entry is not one Moddy Friends writes (" + clip(eo)
                        + "): the file was left as it is");
            if (!seen.add((String) e.get("uuid")))
                throw new BadFriends(where + " lists the account " + e.get("uuid") + " twice: the file was left as it is");
        }
        return doc;
    }

    /** The list in {@code p} (an empty one when there is no file), checked. */
    public static Map<String, Object> read(Path p) {
        if (!Files.exists(p)) return empty();
        Object doc;
        try {
            doc = Json.parse(Files2.readText(p));
        } catch (IOException e) {
            throw new BadFriends(p + " could not be read, so it was left as it is: fix or move it, then try again");
        } catch (Json.JsonError | java.io.UncheckedIOException e) {
            throw new BadFriends(p + " is not readable JSON, so it was left as it is: fix or move it, then try again");
        }
        return check(doc, p);
    }

    public static String dumps(Map<String, Object> doc) {
        return Json.pretty(doc) + "\n";
    }

    /** {@code doc}, checked, into {@code p} atomically (a temporary file in the same folder, then a rename). */
    public static void write(Path p, Map<String, Object> doc) {
        byte[] data = dumps(check(doc, p)).getBytes(StandardCharsets.UTF_8);
        Path tmp = null;
        try {
            Path dir = p.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            tmp = Files.createTempFile(dir, ".friends-", ".tmp");
            Files.write(tmp, data);
            Files2.replace(tmp, p);
        } catch (IOException e) {
            try {
                if (tmp != null) Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // the temporary file stays; the list itself is untouched
            }
            throw new BadFriends(p + " could not be written (" + e.getMessage() + "): it was left as it is");
        }
    }

    public static String nowUtc() {
        return ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> friends(Map<String, Object> doc) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : Json.list(doc.get("friends"))) out.add((Map<String, Object>) o);
        return out;
    }

    /** The friends as the list shows them: by name (case ignored), then by uuid. */
    public static List<Map<String, Object>> ordered(Map<String, Object> doc) {
        List<Map<String, Object>> fl = friends(doc);
        fl.sort(Comparator.comparing((Map<String, Object> e) -> ((String) e.get("name")).toLowerCase(Locale.ROOT))
                .thenComparing(e -> (String) e.get("uuid")));
        return fl;
    }

    /** -> {"added", null}, {"already", null} or {"renamed", the old name}. */
    public static String[] add(Path p, String uuid, String name, String added) {
        if (!(full(Invite.UUID_RE, uuid) && full(Invite.NAME_RE, name)))
            throw new BadFriends("not a Java account: " + Json.repr(name) + " " + Json.repr(uuid));
        Map<String, Object> doc = read(p);
        for (Map<String, Object> e : friends(doc)) {
            if (uuid.equals(e.get("uuid"))) {
                if (name.equals(e.get("name"))) return new String[] {"already", null};
                String old = (String) e.get("name");
                e.put("name", name);
                write(p, doc);
                return new String[] {"renamed", old};
            }
        }
        if (Json.list(doc.get("friends")).size() >= MAX)
            throw new BadFriends("your friends list is full (" + MAX + " friends): remove one first");
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("uuid", uuid);
        e.put("name", name);
        e.put("added", added != null ? added : nowUtc());
        Json.list(doc.get("friends")).add(e);
        write(p, doc);
        return new String[] {"added", null};
    }

    /** The entry {@code key} names: an account id (32 hex digits, dashes and case ignored), else a name (case ignored). */
    public static Map<String, Object> find(Map<String, Object> doc, String key) {
        String k = key == null ? "" : key.strip();
        String u = k.toLowerCase(Locale.ROOT).replace("-", "");
        boolean isId = Invite.UUID_RE.matcher(u).matches();
        for (Map<String, Object> e : friends(doc))
            if ((isId && u.equals(e.get("uuid"))) || ((String) e.get("name")).equalsIgnoreCase(k)) return e;
        return null;
    }

    /** Removes the friend {@code key} names. -> the removed entry, or null (nothing written). */
    public static Map<String, Object> remove(Path p, String key) {
        Map<String, Object> doc = read(p);
        Map<String, Object> e = find(doc, key);
        if (e == null) return null;
        Json.list(doc.get("friends")).removeIf(x -> e.get("uuid").equals(Json.map(x).get("uuid")));
        write(p, doc);
        return e;
    }

    /** Renames friends whose Java name changed ({@code names}: uuid -> the name Mojang gives now). -> [old, new] pairs. */
    public static List<String[]> refresh(Path p, Map<String, String> names) {
        Map<String, Object> doc = read(p);
        List<String[]> changed = new ArrayList<>();
        for (Map<String, Object> e : friends(doc)) {
            String n = names.get(e.get("uuid"));
            if (n != null && !n.isEmpty() && !n.equals(e.get("name")) && Invite.NAME_RE.matcher(n).matches()) {
                changed.add(new String[] {(String) e.get("name"), n});
                e.put("name", n);
            }
        }
        if (!changed.isEmpty()) write(p, doc);
        return changed;
    }
}
