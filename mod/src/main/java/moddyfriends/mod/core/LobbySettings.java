package moddyfriends.mod.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/**
 * The host's lobby setting, "Let my friends see when I'm playing": its own small file beside the friends list
 * ({@code lobby.json}, so {@code friends.json}'s schema is unchanged), shared by every Minecraft version on this
 * computer, like the list.
 *
 * <pre>{"schema": 1, "listed": true}</pre>
 *
 * No file means on (the default). A file that does not read, or has another schema, means OFF until the host sets it
 * again (it holds one switch, so writing over it loses nothing): when in doubt, the host stays unlisted.
 * Minecraft-free.
 */
public final class LobbySettings {
    public static final int SCHEMA = 1;
    public static final String FILE = "lobby.json";

    private LobbySettings() {}

    public enum Status { OK, MISSING, UNREADABLE }

    public record Snapshot(Status status, boolean listed) {}

    public static Path path(Path friendsFile) {
        return friendsFile.toAbsolutePath().resolveSibling(FILE);
    }

    public static Snapshot read(Path file) {
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (NoSuchFileException e) {
            return new Snapshot(Status.MISSING, true);
        } catch (IOException | RuntimeException e) {
            return new Snapshot(Status.UNREADABLE, false);
        }
    }

    public static Snapshot parse(String text) {
        try {
            if (text.startsWith("﻿")) text = text.substring(1);
            if (Json.parse(text) instanceof Map<?, ?> m && m.get("schema") instanceof Long l && l == SCHEMA
                    && m.get("listed") instanceof Boolean b) {
                return new Snapshot(Status.OK, b);
            }
        } catch (IllegalArgumentException e) {
            // falls through: unreadable
        }
        return new Snapshot(Status.UNREADABLE, false);
    }

    public static String serialize(boolean listed) {
        return "{\"schema\": " + SCHEMA + ", \"listed\": " + listed + "}\n";
    }

    /** Writes the setting: a temporary file, then a rename over the old one. */
    public static void write(Path file, boolean listed) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, ".lobby-", ".tmp");
        try {
            Files.writeString(tmp, serialize(listed), StandardCharsets.UTF_8);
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
