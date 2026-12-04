package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;
import static moddyfriends.mod.core.TestMain.yes;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

public class LobbyTest {
    static final String H1 = "0123456789abcdef0123456789abcdef";
    static final String H2 = "c1c7616c14ca47898bca4f68d898a387";
    static final String H3 = "76d044e99bee4cb6a3bdcf83b385ab93";
    static final String FP = "96413a0c5f096ebddf50dd6675f61b977f00c2ac46d559602dd01140ba31e35e";

    static FriendsFile.Snapshot friends(String... uuids) {
        List<FriendsFile.Friend> l = new ArrayList<>();
        for (String u : uuids) l.add(new FriendsFile.Friend(u, "n" + u.substring(0, 4), ""));
        return new FriendsFile.Snapshot(FriendsFile.Status.OK, l, null);
    }

    public void testBaseUrlDefaultAndOverride() {
        eq(URI.create("https://friends.moddythewishwatch.com"), Lobby.baseUrl(null));
        eq(URI.create("https://friends.moddythewishwatch.com"), Lobby.baseUrl("  "));
        eq(URI.create("https://lobby.example.org:8443"), Lobby.baseUrl("https://lobby.example.org:8443/"));
        // plain http only to this computer
        eq(URI.create("http://127.0.0.1:8080"), Lobby.baseUrl("http://127.0.0.1:8080"));
        eq(URI.create("http://localhost:8080"), Lobby.baseUrl("http://localhost:8080/"));
        eq(null, Lobby.baseUrl("http://lobby.example.org"));
        eq(null, Lobby.baseUrl("http://10.0.0.1:8080"));
        eq(null, Lobby.baseUrl("http://127.0.0.1.example.org"));
        eq(null, Lobby.baseUrl("ftp://localhost"));
        eq(null, Lobby.baseUrl("https://u:p" + "@lobby.example.org"));
        eq(null, Lobby.baseUrl("https://lobby.example.org/x"));
        eq(null, Lobby.baseUrl("https://lobby.example.org/?a=b"));
        eq(null, Lobby.baseUrl("not a url"));
        eq(URI.create("https://friends.moddythewishwatch.com/v1/games"), Lobby.call(Lobby.baseUrl(null), "games"));
    }

    public void testServerHashIsMinecrafts() {
        // the well-known values of Minecraft's server hash (signed SHA-1 in hex)
        eq("4ed1f46bbe04bc756bcb17c0c7ce3e4632f06a48", Lobby.serverHash("Notch"));
        eq("-7c9d5b0044c130109a5d7b5fb5c317c02b4e28c1", Lobby.serverHash("jeb_"));
        eq("88e16a1019277b15d58faf0541e11910eb756f6", Lobby.serverHash("simon"));
        eq(Lobby.serverHash("moddy-lobby" + H1), Lobby.serverId(H1));
    }

    public void testNonceAndToken() {
        eq(H1, Lobby.nonce("{\"nonce\": \"" + H1 + "\"}"));
        eq(H1, Lobby.nonce("{\"nonce\": \"" + H1 + "\"}" + " ".repeat(4000)));    // padded answers read
        eq(null, Lobby.nonce("{\"nonce\": \"" + H1.toUpperCase() + "\"}"));
        eq(null, Lobby.nonce("{\"error\": \"no\"}"));
        eq(null, Lobby.nonce("nope"));
        eq(null, Lobby.nonce(null));
        String tok = "abcDEF0123456789_-abcDEF0123456789_-abcdefg";
        eq(tok, Lobby.token("{\"token\": \"" + tok + "\"}"));
        eq(null, Lobby.token("{\"token\": \"a b\"}"));
        eq(null, Lobby.token("{\"token\": \"short\"}"));
    }

    public void testGamesAreChecked() {
        String good = "{\"host\": \"" + H1 + "\", \"name\": \"wishcraft0001\", \"address\": \"claim-uproot.ca.e4mc.link\","
                + " \"port\": 25565, \"mc\": \"1.21.8\", \"amp\": \"" + FP + "\"}";
        String noAmp = "{\"host\": \"" + H2 + "\", \"name\": \"Other_1\", \"address\": \"a.b.e4mc.link\", \"port\": 25565,"
                + " \"mc\": \"1.21.4\", \"amp\": null}";
        String badAddr = "{\"host\": \"" + H3 + "\", \"name\": \"x\", \"address\": \"evil.example.com\", \"port\": 25565, \"mc\": \"1.21.8\"}";
        String badPort = "{\"host\": \"" + H3 + "\", \"name\": \"x\", \"address\": \"a.e4mc.link\", \"port\": 0, \"mc\": \"1.21.8\"}";
        String badName = "{\"host\": \"" + H3 + "\", \"name\": \"\\u00a7cRed\", \"address\": \"a.e4mc.link\", \"port\": 1, \"mc\": \"1.21.8\"}";
        String badAmp = "{\"host\": \"" + H3 + "\", \"name\": \"x\", \"address\": \"a.e4mc.link\", \"port\": 1, \"mc\": \"1.21.8\", \"amp\": \"zz\"}";
        List<Lobby.Game> g = Lobby.games("{\"games\": [" + good + ", " + noAmp + ", " + badAddr + ", " + badPort + ", "
                + badName + ", " + badAmp + ", 7]}");
        eq(2, g.size());
        eq(new Lobby.Game(H1, "wishcraft0001", "claim-uproot.ca.e4mc.link", 25565, "1.21.8", FP), g.get(0));
        eq(null, g.get(1).amp());
        eq(List.of(), Lobby.games("{\"games\": []}"));
        eq(null, Lobby.games("{\"error\": \"no\"}"));
        eq(null, Lobby.games("<html>"));
    }

    public void testAddressRule() {
        yes(Lobby.validAddress("claim-uproot.ca.e4mc.link"), "a relay domain");
        yes(Lobby.validAddress("x.e4mc.link"), "one label");
        yes(!Lobby.validAddress("e4mc.link"), "no label");
        yes(!Lobby.validAddress("Claim.e4mc.link"), "upper case");
        yes(!Lobby.validAddress("a.e4mc.link.evil.com"), "another domain");
        yes(!Lobby.validAddress("a.e4mc.link:25565"), "a port");
    }

    public void testBodies() {
        eq("{\"name\": \"wishcraft0001\", \"nonce\": \"" + H1 + "\"}", Lobby.sessionBody("wishcraft0001", H1));
        Lobby.Ad ad = new Lobby.Ad("a.e4mc.link", 25565, "1.21.8", FP, List.of(H1, H2));
        String body = Lobby.advertiseBody("TOKEN", ad);
        eq("{\"token\": \"TOKEN\", \"address\": \"a.e4mc.link\", \"port\": 25565, \"mc\": \"1.21.8\", \"amp\": \"" + FP
                + "\", \"allow\": [\"" + H1 + "\", \"" + H2 + "\"]}", body);
        yes(Json.parse(body) instanceof java.util.Map, "valid JSON");
        yes(!Lobby.advertiseBody("T", new Lobby.Ad("a.e4mc.link", 25565, "1.21.8", null, List.of(H1))).contains("amp"),
                "no amp field without a fingerprint");
    }

    public void testDesired() {
        FriendsFile.Snapshot two = friends(H2, H1);
        Lobby.Ad ad = Lobby.desired(true, "a.e4mc.link", 25565, FP, "1.21.8", two);
        eq(List.of(H1, H2), ad.allow());                                   // sorted, so a re-read is the same ad
        eq(FP, ad.amp());
        eq(null, Lobby.desired(false, "a.e4mc.link", 25565, FP, "1.21.8", two));    // the host turned it off
        eq(null, Lobby.desired(true, null, 25565, FP, "1.21.8", two));              // not hosting
        eq(null, Lobby.desired(true, "localhost", 25565, FP, "1.21.8", two));       // not an e4mc address
        eq(null, Lobby.desired(true, "a.e4mc.link", 25565, FP, "1.21.8", friends()));  // nobody to show it to
        eq(null, Lobby.desired(true, "a.e4mc.link", 25565, FP, "1.21.8",
                new FriendsFile.Snapshot(FriendsFile.Status.UNREADABLE, List.of(), "x")));
        eq(null, Lobby.desired(true, "a.e4mc.link", 25565, "nothex", "1.21.8", two).amp());
        List<String> many = new ArrayList<>();
        for (int k = 0; k < 250; k++) many.add(String.format("%032x", k + 1));
        eq(200, Lobby.desired(true, "a.e4mc.link", 25565, null, "1.21.8", friends(many.toArray(new String[0]))).allow().size());
    }

    public void testRuleM() {
        Lobby.Game a = new Lobby.Game(H1, "Zed", "a.e4mc.link", 25565, "1.21.8", FP);
        Lobby.Game b = new Lobby.Game(H2, "amy", "b.e4mc.link", 25565, "1.21.4", null);
        Lobby.Game stranger = new Lobby.Game(H3, "Stranger", "c.e4mc.link", 25565, "1.21.8", null);
        List<Lobby.Shown> s = Lobby.visible(List.of(a, stranger, b, a), friends(H1, H2), "1.21.8");
        eq(2, s.size());                                                    // the stranger dropped, the repeat too
        eq("amy", s.get(0).game().name());                                  // by name
        yes(!s.get(0).joinable(), "another version is shown greyed");
        yes(s.get(1).joinable(), "same version joins");
        eq("Playing on 1.21.4", Lobby.versionLine(s.get(0)));
        eq("Minecraft 1.21.8", Lobby.versionLine(s.get(1)));
        eq(List.of(), Lobby.visible(List.of(a), friends(), "1.21.8"));      // not on MY list: nothing
        eq(List.of(), Lobby.visible(List.of(a), new FriendsFile.Snapshot(FriendsFile.Status.UNREADABLE, List.of(), "x"), "1.21.8"));
        eq(List.of(), Lobby.visible(null, friends(H1), "1.21.8"));
    }

    public void testWordsAndJoinAddress() {
        eq("ExamplePlayer isn't hosting a game you can join right now.", Lobby.notHosting("ExamplePlayer"));
        Lobby.Game a = new Lobby.Game(H1, "Zed", "a.e4mc.link", 25565, "1.21.8", FP);
        eq("a.e4mc.link#amp1=" + FP, Lobby.joinAddress(a, true));
        eq("a.e4mc.link", Lobby.joinAddress(a, false));
        eq("a.e4mc.link:1234", Lobby.joinAddress(new Lobby.Game(H1, "Zed", "a.e4mc.link", 1234, "1.21.8", null), true));
        // the join address carries the same pin the invite would, so the invite's approval rule applies unchanged
        eq(new AmpApproval.Pin("a.e4mc.link:25565", FP), AmpApproval.fromAddress(Lobby.joinAddress(a, true)));
    }
}
