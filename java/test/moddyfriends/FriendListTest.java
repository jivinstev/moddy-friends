package moddyfriends;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The friends list (FriendList) and the {@code friends} command (tests/test_friends.py). The cases in
 * tests/fixtures/friends/ are the Python tests' too, so the two installers read and write the file the same way, byte
 * for byte.
 */
public class FriendListTest extends Case {
    static final Path FIX = T.root().resolve("tests/fixtures/friends");

    static List<Object> load(String name) throws Exception {
        return Json.list(Json.parse(new String(Files.readAllBytes(FIX.resolve(name)), StandardCharsets.UTF_8)));
    }

    public void testTheSharedCases() throws Exception {
        List<Object> cases = load("cases.json");
        T.check(cases.size() > 15, "the shared cases are there");
        int n = 0;
        for (Object o : cases) {
            Map<String, Object> c = Json.map(o);
            String why = (String) c.get("why");
            Path d = tmp.resolve("case" + n++);
            Files.createDirectories(d);
            Path p = d.resolve("friends.json");
            String before = (String) c.get("before");
            if (before != null) Files.write(p, before.getBytes(StandardCharsets.UTF_8));
            List<Object> op = Json.list(c.get("op"));
            try {
                Object got;
                switch ((String) op.get(0)) {
                    case "add": {
                        String[] r = FriendList.add(p, (String) op.get(1), (String) op.get(2), (String) op.get(3));
                        got = new ArrayList<Object>(java.util.Arrays.asList(r[0], r[1]));
                        break;
                    }
                    case "remove": {
                        Map<String, Object> e = FriendList.remove(p, (String) op.get(1));
                        got = e == null ? null : e.get("uuid");
                        break;
                    }
                    case "list": {
                        List<Object> l = new ArrayList<>();
                        for (Map<String, Object> e : FriendList.ordered(FriendList.read(p))) l.add(e.get("uuid"));
                        got = l;
                        break;
                    }
                    default: {
                        Map<String, String> names = new LinkedHashMap<>();
                        for (Map.Entry<String, Object> e : Json.map(op.get(1)).entrySet()) names.put(e.getKey(), (String) e.getValue());
                        List<Object> l = new ArrayList<>();
                        for (String[] x : FriendList.refresh(p, names)) l.add(new ArrayList<Object>(List.of(x[0], x[1])));
                        got = l;
                    }
                }
                T.check(!c.containsKey("error"), why + ": no error, but one was expected: " + c.get("error"));
                T.eq(c.get("result"), got, why);
            } catch (FriendList.BadFriends e) {
                Object want = c.get("error");
                T.eq(want == null ? "(no error expected)" : ((String) want).replace("{path}", p.toString()), e.getMessage(), why);
            }
            String after = Files.exists(p) ? new String(Files.readAllBytes(p), StandardCharsets.UTF_8) : null;
            T.eq(c.get("after") == null ? before : c.get("after"), after, why);
            T.eq(after != null ? List.of("friends.json") : List.of(), Case.names(d), why + ": no temporary file is left");
        }
    }

    public void testTheSharedPaths() throws Exception {
        for (Object o : load("paths.json")) {
            Map<String, Object> c = Json.map(o);
            Map<String, String> env = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : Json.map(c.get("env")).entrySet()) env.put(e.getKey(), (String) e.getValue());
            Path got = FriendList.defaultPath(env, (String) c.get("platform"), Path.of((String) c.get("home")));
            T.eq(c.get("want"), got.toString().replace('\\', '/'), String.valueOf(c));
        }
    }

    public void testAChangeIsMadeToTheFileAsItIsThen() throws Exception {
        Path p = tmp.resolve("x/friends.json");
        FriendList.add(p, "0".repeat(31) + "1", "One", "2026-12-04T00:00:00Z");
        // the game adds a friend behind this installer's back
        Map<String, Object> doc = Json.map(Json.parse(Files.readString(p)));
        Json.list(doc.get("friends")).add(Json.obj("uuid", "0".repeat(31) + "2", "name", "Two", "added", "2026-12-04T00:00:01Z",
                "by", "mod"));
        Files.writeString(p, Json.compact(doc));
        FriendList.add(p, "0".repeat(31) + "3", "Three", "2026-12-04T00:00:02Z");
        List<Object> names = new ArrayList<>();
        for (Object e : Json.list(FriendList.read(p).get("friends"))) names.add(Json.map(e).get("name"));
        T.eq(List.of("One", "Two", "Three"), names);
        T.eq("mod", Json.map(Json.list(FriendList.read(p).get("friends")).get(1)).get("by"));
        T.eq(FriendList.dumps(FriendList.read(p)), Files.readString(p));
    }

    // ── the command ───────────────────────────────────────────────────────────────────────────────────────────────

    Path ff;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        ff = tmp.resolve("data/moddy-friends/friends.json");
        w.accounts.put("bea_2", Json.obj("id", "fedcba98-7654-3210-fedc-ba9876543210", "name", "Bea_2"));
    }

    int friends(String... argv) throws Exception {
        List<String> a = new ArrayList<>(List.of("friends"));
        a.addAll(List.of(argv));
        a.addAll(List.of("--friends-file", ff.toString()));
        return cli(a.toArray(new String[0]));
    }

    public void testAddListRemove() throws Exception {
        T.eq(0, friends("list"));
        T.eq(List.of("Your friends list is empty: add a friend by their Java name with: friends add NAME", "(kept in " + ff + ")"), log);
        log.clear();
        T.eq(0, friends("add", "exampleplayer"));
        T.eq(0, friends("add", "BEA_2"));
        T.eq(0, friends("add", "ExamplePlayer"));
        T.eq(List.of("Added ExamplePlayer to your friends.", "Added Bea_2 to your friends.",
                "ExamplePlayer is already on your friends list."), log);
        log.clear();
        friends("list");
        T.eq(List.of("Your friends (2): only they can join the games you host.", "  Bea_2  fedcba9876543210fedcba9876543210",
                "  ExamplePlayer  " + World.UUID, "(kept in " + ff + ")"), log);
        log.clear();
        T.eq(0, friends("remove", "bea_2"));
        T.eq(0, friends("remove", World.UUID));
        T.eq(List.of("Removed Bea_2 from your friends.", "Removed ExamplePlayer from your friends."), log);
        T.eq(List.of(), FriendList.read(ff).get("friends"));
    }

    public void testARenamedAccountIsUpdated() throws Exception {
        friends("add", "exampleplayer");
        w.accounts.put("newname", Json.obj("id", World.UUID, "name", "NewName"));
        log.clear();
        friends("add", "newname");
        T.eq(List.of("NewName is already on your friends list (as ExamplePlayer): the name is updated."), log);
    }

    public void testRefusalsInTheExistingWords() throws Exception {
        T.raises(Refuse.class, "'x!' is not a Java Edition name (3-16 letters, digits or _)", () -> friends("add", "x!"));
        T.raises(Refuse.class, "there is no Java Edition account named 'nobody_here': check the spelling (it is their in-game name)",
                () -> friends("add", "nobody_here"));
        w.mojangDown = true;
        T.raises(Refuse.class, "Mojang's name lookup could not be reached", () -> friends("add", "exampleplayer"));
        T.raises(Refuse.class, "'Nobody' is not on your friends list", () -> friends("remove", "Nobody"));
        T.raises(Refuse.class, "friends add needs a friend's Java name: friends add NAME", () -> friends("add"));
        T.raises(Refuse.class, "friends list takes no name (got 'x')", () -> friends("list", "x"));
        T.check(!Files.exists(ff), "nothing written");
    }

    public void testAFileItCannotReadIsLeftAndSaid() throws Exception {
        Files.createDirectories(ff.getParent());
        Files.writeString(ff, "{\"schema\": 2, \"friends\": []}\n");
        T.raises(Refuse.class, "is schema 2; this installer reads 1", () -> friends("add", "exampleplayer"));
        T.eq("{\"schema\": 2, \"friends\": []}\n", Files.readString(ff));
    }

    public void testNoNetworkForListAndRemove() throws Exception {
        friends("list");
        T.raises(Refuse.class, "is not on your friends list", () -> friends("remove", "x"));
        T.eq(List.of(), w.calls);
    }

    public void testTheCommandLineSaysWhatItTakes() {
        java.util.Map<String, String> hidden = new java.util.HashMap<>();
        hidden.put("--friends-file", null);
        T.raises(Cli.Usage.class, "the following arguments are required: action", () -> Cli.parse(new String[]{"friends"}, hidden));
        T.raises(Cli.Usage.class, "argument action: invalid choice: 'show' (choose from 'list', 'add', 'remove')",
                () -> Cli.parse(new String[]{"friends", "show"}, hidden));
        T.raises(Cli.Usage.class, "unrecognized arguments: c", () -> Cli.parse(new String[]{"friends", "add", "b", "c"}, hidden));
    }
}
