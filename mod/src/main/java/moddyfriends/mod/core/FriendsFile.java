package moddyfriends.mod.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The host's friends list: one file per computer user, shared by the installer and this mod
 * (docs/FRIENDS_MOD_PLAN.md, "The friends list"). Minecraft-free.
 *
 * <pre>{"schema": 1,
 *  "friends": [{"uuid": "0123456789abcdef0123456789abcdef", "name": "ExamplePlayer", "added": "2026-12-04T10:00:00Z"}]}</pre>
 *
 * <ul>
 *   <li>{@code uuid}, 32 lowercase hex with no dashes, is who the friend is; {@code name} is for display.</li>
 *   <li>At most {@value #MAX} friends, no repeated uuid.</li>
 *   <li>A file that does not parse, or whose {@code schema} is not 1, is never overwritten: it reads as
 *       {@link Status#UNREADABLE}, and the join rule then admits no guest.</li>
 *   <li>A writer re-reads the file first and merges by uuid, then writes a temporary file and renames it over the old
 *       one, so the installer and a running game cannot lose each other's change.</li>
 * </ul>
 */
public final class FriendsFile {
    public static final int SCHEMA = 1;
    public static final int MAX = 200;
    private static final Pattern UUID_HEX = Pattern.compile("[0-9a-f]{32}");

    private FriendsFile() {}

    /** One friend. {@code added} is an ISO-8601 UTC time, as written; it may be empty in a hand-made file. */
    public record Friend(String uuid, String name, String added) {}

    public enum Status { OK, MISSING, UNREADABLE }

    /** What a read found. A MISSING file is an empty list (nobody added yet); UNREADABLE carries why. */
    public record Snapshot(Status status, List<Friend> friends, String problem) {
        public boolean readable() {
            return status != Status.UNREADABLE;
        }

        public Friend find(String uuidHex) {
            for (Friend f : friends) if (f.uuid().equals(uuidHex)) return f;
            return null;
        }
    }

    /** Thrown by {@link #add} and {@link #remove} when the change cannot be written; the message is for the player. */
    public static final class WriteRefused extends IOException {
        public WriteRefused(String message) {
            super(message);
        }
    }

    /** Where the file lives for this computer user (the plan's table). */
    public static Path defaultPath(String osName, Map<String, String> env, String userHome) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = env.get("APPDATA");
            Path base = appData != null && !appData.isEmpty() ? Path.of(appData) : Path.of(userHome, "AppData", "Roaming");
            return base.resolve("moddy-friends").resolve("friends.json");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return Path.of(userHome, "Library", "Application Support", "moddy-friends", "friends.json");
        }
        String xdg = env.get("XDG_DATA_HOME");
        // judged as a POSIX path whatever the host OS (Path.of("/x").isAbsolute() is false on Windows)
        Path base = xdg != null && xdg.startsWith("/") ? Path.of(xdg) : Path.of(userHome, ".local", "share");
        return base.resolve("moddy-friends").resolve("friends.json");
    }

    /** This computer user's file, from the running JVM. */
    public static Path defaultPath() {
        return defaultPath(System.getProperty("os.name", ""), System.getenv(), System.getProperty("user.home", "."));
    }

    /** A Java UUID as the file writes it: 32 lowercase hex, no dashes. */
    public static String hex(UUID u) {
        return u.toString().replace("-", "").toLowerCase(Locale.ROOT);
    }

    public static UUID uuidOf(String hex) {
        if (hex == null || !UUID_HEX.matcher(hex).matches()) throw new IllegalArgumentException("not a 32-hex uuid");
        return UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-"
                + hex.substring(16, 20) + "-" + hex.substring(20));
    }

    public static boolean validUuid(String hex) {
        return hex != null && UUID_HEX.matcher(hex).matches();
    }

    /** A name as Mojang gives it: 1 to 25 characters with no control characters or spaces. */
    public static boolean validName(String name) {
        if (name == null || name.isEmpty() || name.length() > 25) return false;
        for (int k = 0; k < name.length(); k++) {
            char c = name.charAt(k);
            if (c <= 0x20 || c == 0x7f) return false;
        }
        return true;
    }

    public static Snapshot read(Path file) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return new Snapshot(Status.MISSING, List.of(), null);
        } catch (IOException | RuntimeException e) {
            return new Snapshot(Status.UNREADABLE, List.of(), "it could not be opened (" + e.getClass().getSimpleName() + ")");
        }
        return parse(text);
    }

    /** The file's text, judged. Never throws. */
    public static Snapshot parse(String text) {
        Object root;
        try {
            if (text.startsWith("﻿")) text = text.substring(1);
            root = Json.parse(text);
        } catch (IllegalArgumentException e) {
            return bad("it is not valid JSON (" + e.getMessage() + ")");
        }
        if (!(root instanceof Map<?, ?> m)) return bad("it is not a JSON object");
        Object schema = m.get("schema");
        if (!(schema instanceof Long l) || l != SCHEMA) return bad("its schema is " + schema + ", not " + SCHEMA);
        Object list = m.get("friends");
        if (!(list instanceof List<?> items)) return bad("it has no \"friends\" list");
        List<Friend> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> f)) return bad("a friend is not a JSON object");
            Object u = f.get("uuid"), n = f.get("name"), a = f.get("added");
            if (!(u instanceof String us) || !validUuid(us)) return bad("a friend's uuid is not 32 lowercase hex");
            if (!(n instanceof String ns)) return bad("a friend has no name");
            if (a != null && !(a instanceof String)) return bad("a friend's \"added\" is not text");
            if (!seen.add(us)) return bad("the uuid " + us + " is listed twice");
            out.add(new Friend(us, ns, a == null ? "" : (String) a));
        }
        if (out.size() > MAX) return bad("it lists more than " + MAX + " friends");
        return new Snapshot(Status.OK, Collections.unmodifiableList(out), null);
    }

    private static Snapshot bad(String why) {
        return new Snapshot(Status.UNREADABLE, List.of(), why);
    }

    /** The file's text for a list (the plan's layout: one friend per line). */
    public static String serialize(List<Friend> friends) {
        StringBuilder b = new StringBuilder("{\"schema\": ").append(SCHEMA).append(",\n \"friends\": [");
        for (int k = 0; k < friends.size(); k++) {
            Friend f = friends.get(k);
            b.append(k == 0 ? "\n  " : ",\n  ").append("{\"uuid\": ").append(Json.quote(f.uuid()))
                    .append(", \"name\": ").append(Json.quote(f.name()))
                    .append(", \"added\": ").append(Json.quote(f.added())).append('}');
        }
        return b.append(friends.isEmpty() ? "]}\n" : "\n ]}\n").toString();
    }

    public static String now(Instant t) {
        return t.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /**
     * Adds a friend, or refreshes the name of one already there. Re-reads the file first (merge by uuid) and never
     * writes over an unreadable one.
     */
    public static Snapshot add(Path file, String uuidHex, String name, Instant when) throws IOException {
        if (!validUuid(uuidHex)) throw new WriteRefused("That is not a Minecraft account id.");
        if (!validName(name)) throw new WriteRefused("That is not a Minecraft name.");
        Snapshot cur = read(file);
        if (!cur.readable()) throw new WriteRefused("Your friends list could not be read, so it was left alone: " + cur.problem() + ".");
        List<Friend> next = new ArrayList<>(cur.friends());
        Friend old = cur.find(uuidHex);
        if (old != null) {
            if (old.name().equals(name)) return cur;
            next.set(next.indexOf(old), new Friend(uuidHex, name, old.added()));
        } else {
            if (next.size() >= MAX) throw new WriteRefused("Your friends list is full (" + MAX + " friends). Remove someone first.");
            next.add(new Friend(uuidHex, name, now(when)));
        }
        write(file, next);
        return new Snapshot(Status.OK, Collections.unmodifiableList(next), null);
    }

    /** Removes a friend by uuid (re-reading first); removing someone not there changes nothing. */
    public static Snapshot remove(Path file, String uuidHex) throws IOException {
        Snapshot cur = read(file);
        if (!cur.readable()) throw new WriteRefused("Your friends list could not be read, so it was left alone: " + cur.problem() + ".");
        Friend old = cur.find(uuidHex);
        if (old == null) return cur;
        List<Friend> next = new ArrayList<>(cur.friends());
        next.remove(old);
        write(file, next);
        return new Snapshot(Status.OK, Collections.unmodifiableList(next), null);
    }

    /** Temporary file beside the target, then a rename over it. */
    static void write(Path file, List<Friend> friends) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, ".friends-", ".tmp");
        try {
            Files.writeString(tmp, serialize(friends), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
