package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;
import static moddyfriends.mod.core.TestMain.yes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public class FriendsFileTest {
    static final String A = "0123456789abcdef0123456789abcdef";
    static final String B = "c1c7616c14ca47898bca4f68d898a387";
    static final Instant T = Instant.parse("2026-12-04T10:00:00.123Z");

    Path tmp() throws IOException {
        Path d = Files.createTempDirectory("mf-test");
        return d.resolve("sub").resolve("friends.json");
    }

    public void testPaths() {
        eq(Path.of("C:/Users/k/AppData/Roaming", "moddy-friends", "friends.json"),
                FriendsFile.defaultPath("Windows 11", Map.of("APPDATA", "C:/Users/k/AppData/Roaming"), "C:/Users/k"));
        eq(Path.of("/Users/k/Library/Application Support/moddy-friends/friends.json"),
                FriendsFile.defaultPath("Mac OS X", Map.of(), "/Users/k"));
        eq(Path.of("/home/k/.local/share/moddy-friends/friends.json"), FriendsFile.defaultPath("Linux", Map.of(), "/home/k"));
        eq(Path.of("/x/data/moddy-friends/friends.json"),
                FriendsFile.defaultPath("Linux", Map.of("XDG_DATA_HOME", "/x/data"), "/home/k"));
        // a relative XDG_DATA_HOME is ignored, as the XDG spec says
        eq(Path.of("/home/k/.local/share/moddy-friends/friends.json"),
                FriendsFile.defaultPath("Linux", Map.of("XDG_DATA_HOME", "rel"), "/home/k"));
    }

    public void testPlanExampleReads() {
        FriendsFile.Snapshot s = FriendsFile.parse("{\"schema\": 1,\n \"friends\": [{\"uuid\": \"" + A
                + "\", \"name\": \"ExamplePlayer\", \"added\": \"2026-12-04T10:00:00Z\"}]}");
        eq(FriendsFile.Status.OK, s.status());
        eq("ExamplePlayer", s.find(A).name());
    }

    public void testUnreadableCases() {
        String[] bad = {"", "nope", "[]", "{\"schema\": 2, \"friends\": []}", "{\"schema\": \"1\", \"friends\": []}",
                "{\"friends\": []}", "{\"schema\": 1}", "{\"schema\": 1, \"friends\": [{\"uuid\": \"ABC\", \"name\": \"x\"}]}",
                "{\"schema\": 1, \"friends\": [{\"uuid\": \"" + A.toUpperCase() + "\", \"name\": \"x\"}]}",
                "{\"schema\": 1, \"friends\": [{\"uuid\": \"" + A + "\"}]}",
                "{\"schema\": 1, \"friends\": [{\"uuid\": \"" + A + "\", \"name\": \"x\"}, {\"uuid\": \"" + A + "\", \"name\": \"y\"}]}"};
        for (String b : bad) eq(FriendsFile.Status.UNREADABLE, FriendsFile.parse(b).status());
    }

    public void testMissingIsEmpty() throws IOException {
        FriendsFile.Snapshot s = FriendsFile.read(tmp());
        eq(FriendsFile.Status.MISSING, s.status());
        yes(s.readable() && s.friends().isEmpty(), "missing reads as an empty list");
    }

    public void testAddRemoveRoundTrip() throws IOException {
        Path f = tmp();
        FriendsFile.add(f, A, "ExamplePlayer", T);
        FriendsFile.add(f, B, "wishcraft0002", T);
        String text = Files.readString(f);
        eq("{\"schema\": 1,\n \"friends\": [\n  {\"uuid\": \"" + A + "\", \"name\": \"ExamplePlayer\", \"added\": \"2026-12-04T10:00:00Z\"},\n"
                + "  {\"uuid\": \"" + B + "\", \"name\": \"wishcraft0002\", \"added\": \"2026-12-04T10:00:00Z\"}\n ]}\n", text);
        // a rename keeps the date and the place
        FriendsFile.add(f, A, "NewName", T.plusSeconds(99));
        FriendsFile.Snapshot s = FriendsFile.read(f);
        eq("NewName", s.friends().get(0).name());
        eq("2026-12-04T10:00:00Z", s.friends().get(0).added());
        FriendsFile.remove(f, A);
        eq(1, FriendsFile.read(f).friends().size());
        FriendsFile.remove(f, B);
        eq("{\"schema\": 1,\n \"friends\": []}\n", Files.readString(f));
        try (var l = Files.list(f.getParent())) {
            eq(1L, l.count());          // no temporary file left behind
        }
    }

    public void testMergesAnotherWritersChange() throws IOException {
        Path f = tmp();
        FriendsFile.add(f, A, "One", T);
        // another writer (the installer) adds B behind our back; our next add must keep it
        Files.writeString(f, FriendsFile.serialize(java.util.List.of(new FriendsFile.Friend(A, "One", "2026-12-04T10:00:00Z"),
                new FriendsFile.Friend(B, "Two", "2026-12-04T11:00:00Z"))), StandardCharsets.UTF_8);
        String c = "aaaaaaaaaaaa4aaa8aaaaaaaaaaaaaaa";
        FriendsFile.add(f, c, "Three", T);
        eq(3, FriendsFile.read(f).friends().size());
    }

    public void testNeverOverwritesUnreadable() throws IOException {
        Path f = tmp();
        Files.createDirectories(f.getParent());
        String other = "{\"schema\": 2, \"friends\": [], \"future\": true}";
        Files.writeString(f, other);
        for (Runnable r : new Runnable[]{() -> call(() -> FriendsFile.add(f, A, "x", T)), () -> call(() -> FriendsFile.remove(f, A))}) {
            try {
                r.run();
                throw new AssertionError("wrote over an unreadable file");
            } catch (RuntimeException e) {
                yes(e.getCause() instanceof FriendsFile.WriteRefused, "refused: " + e.getCause());
            }
        }
        eq(other, Files.readString(f));
    }

    public void testLimitAndValidation() throws IOException {
        Path f = tmp();
        java.util.List<FriendsFile.Friend> many = new java.util.ArrayList<>();
        for (int k = 0; k < FriendsFile.MAX; k++) many.add(new FriendsFile.Friend(String.format("%032x", k), "p" + k, ""));
        Files.createDirectories(f.getParent());
        Files.writeString(f, FriendsFile.serialize(many));
        eq(FriendsFile.Status.OK, FriendsFile.read(f).status());
        try {
            FriendsFile.add(f, A, "x", T);
            throw new AssertionError("201st friend accepted");
        } catch (FriendsFile.WriteRefused expected) {
            yes(expected.getMessage().contains("full"), expected.getMessage());
        }
        try {
            FriendsFile.add(f, "0123", "x", T);
            throw new AssertionError("bad uuid accepted");
        } catch (FriendsFile.WriteRefused expected) {
            // fine
        }
    }

    public void testHex() {
        UUID u = UUID.fromString("c1c7616c-14ca-4789-8bca-4f68d898a387");
        eq(B, FriendsFile.hex(u));
        eq(u, FriendsFile.uuidOf(B));
    }

    interface Io {
        void run() throws IOException;
    }

    static void call(Io io) {
        try {
            io.run();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
