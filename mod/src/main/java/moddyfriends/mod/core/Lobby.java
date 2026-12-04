package moddyfriends.mod.core;

import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The friends lobby's wire format, on the mod's side (docs/LOBBY_PROTOCOL.md): where the lobby is, the sign-in's
 * server id, the bodies the mod sends and the answers it accepts. Minecraft-free. Every value from the lobby is checked
 * against the same patterns the lobby checks; anything else is dropped, never shown.
 */
public final class Lobby {
    private Lobby() {}

    public static final String DEFAULT_URL = "https://friends.moddythewishwatch.com";
    /** The ONLY override of the lobby's address: a JVM property, for tests. */
    public static final String URL_PROPERTY = "moddyfriends.lobbyUrl";
    public static final String SERVER_ID_PREFIX = "moddy-lobby";
    public static final int MAX_ALLOW = 200;

    private static final Pattern NONCE = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{16,128}");
    private static final Pattern UUID_HEX = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    public static final Pattern ADDRESS = Pattern.compile("[a-z0-9-]{1,63}(\\.[a-z0-9-]{1,63})*\\.e4mc\\.link");
    private static final Pattern MC = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){1,3}([-+.][A-Za-z0-9.]{1,16})?");
    private static final Pattern AMP = Pattern.compile("[0-9a-f]{64}");

    /**
     * The lobby's base URL. With no override it is {@link #DEFAULT_URL}. An override must be https with a host, or
     * plain http to localhost or 127.0.0.1 only, with no user, query or fragment; anything else returns null (the
     * lobby is then off: a test property must never send a player's sign-in anywhere unexpected).
     */
    public static URI baseUrl(String override) {
        String s = override == null || override.isBlank() ? DEFAULT_URL : override.trim();
        URI u;
        try {
            u = new URI(s);
        } catch (Exception e) {
            return null;
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        String host = u.getHost();
        if (host == null || host.isEmpty() || u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null) return null;
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        if (!path.isEmpty() && !path.equals("/")) return null;
        if (scheme.equals("http")) {
            if (!host.equals("localhost") && !host.equals("127.0.0.1")) return null;
        } else if (!scheme.equals("https")) {
            return null;
        }
        int port = u.getPort();
        return URI.create(scheme + "://" + host + (port > 0 ? ":" + port : ""));
    }

    /** One call's URL: {@code base + /v1/<call>}. No identifier is ever in a URL. */
    public static URI call(URI base, String name) {
        return URI.create(base + "/v1/" + name);
    }

    /** Minecraft's server hash: SHA-1 of the text, as a signed number in hex (as a server join computes it). */
    public static String serverHash(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.ISO_8859_1));
            return new BigInteger(d).toString(16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The server id the game hands Mojang's joinServer for a lobby nonce. */
    public static String serverId(String nonce) {
        return serverHash(SERVER_ID_PREFIX + nonce);
    }

    // ---- answers --------------------------------------------------------------------------------------------------

    private static Map<?, ?> object(String body) {
        try {
            Object o = Json.parse(body == null ? "" : body.trim());
            return o instanceof Map<?, ?> m ? m : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** {@code /v1/challenge}'s nonce, or null. */
    public static String nonce(String body) {
        Map<?, ?> m = object(body);
        return m != null && m.get("nonce") instanceof String s && NONCE.matcher(s).matches() ? s : null;
    }

    /** {@code /v1/session}'s token, or null. */
    public static String token(String body) {
        Map<?, ?> m = object(body);
        return m != null && m.get("token") instanceof String s && TOKEN.matcher(s).matches() ? s : null;
    }

    /** One advertisement the lobby gave a friend. {@code amp} may be null. */
    public record Game(String host, String name, String address, int port, String mc, String amp) {}

    /** {@code /v1/games}'s list, each entry checked; an entry that fails a check is dropped. Null: not an answer. */
    public static List<Game> games(String body) {
        Map<?, ?> m = object(body);
        if (m == null || !(m.get("games") instanceof List<?> items)) return null;
        List<Game> out = new ArrayList<>();
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> g)) continue;
            Object host = g.get("host"), name = g.get("name"), address = g.get("address"), port = g.get("port"),
                    mc = g.get("mc"), amp = g.get("amp");
            if (!(host instanceof String h) || !UUID_HEX.matcher(h).matches()) continue;
            if (!(name instanceof String n) || !NAME.matcher(n).matches()) continue;
            if (!(address instanceof String a) || !validAddress(a)) continue;
            if (!(port instanceof Long p) || p < 1 || p > 65535) continue;
            if (!(mc instanceof String v) || !MC.matcher(v).matches()) continue;
            String ampOk = null;
            if (amp instanceof String s && AMP.matcher(s).matches()) ampOk = s;
            else if (amp != null) continue;
            out.add(new Game(h, n, a, (int) (long) p, v, ampOk));
        }
        return out;
    }

    public static boolean validAddress(String a) {
        return a != null && a.length() <= 253 && ADDRESS.matcher(a).matches();
    }

    public static boolean validMc(String v) {
        return v != null && MC.matcher(v).matches();
    }

    // ---- requests -------------------------------------------------------------------------------------------------

    public static String sessionBody(String name, String nonce) {
        return "{\"name\": " + Json.quote(name) + ", \"nonce\": " + Json.quote(nonce) + "}";
    }

    public static String tokenBody(String token) {
        return "{\"token\": " + Json.quote(token) + "}";
    }

    /** What a host advertises. {@code allow} is sorted and has no repeats; {@code amp} may be null. */
    public record Ad(String address, int port, String mc, String amp, List<String> allow) {}

    public static String advertiseBody(String token, Ad ad) {
        StringBuilder b = new StringBuilder("{\"token\": ").append(Json.quote(token))
                .append(", \"address\": ").append(Json.quote(ad.address()))
                .append(", \"port\": ").append(ad.port())
                .append(", \"mc\": ").append(Json.quote(ad.mc()));
        if (ad.amp() != null) b.append(", \"amp\": ").append(Json.quote(ad.amp()));
        b.append(", \"allow\": [");
        for (int k = 0; k < ad.allow().size(); k++) b.append(k == 0 ? "" : ", ").append(Json.quote(ad.allow().get(k)));
        return b.append("]}").toString();
    }

    /**
     * The advertisement a host should have now, or null for none. Hosting needs an e4mc address, the setting on, a
     * readable friends list with at least one friend; the first {@value #MAX_ALLOW} friends are the allow list.
     */
    public static Ad desired(boolean listed, String host, int port, String fingerprint, String mc, FriendsFile.Snapshot friends) {
        if (!listed || host == null || !validAddress(host) || port < 1 || port > 65535 || !validMc(mc)) return null;
        if (friends == null || !friends.readable() || friends.friends().isEmpty()) return null;
        Set<String> allow = new TreeSet<>();
        for (FriendsFile.Friend f : friends.friends()) {
            if (allow.size() >= MAX_ALLOW) break;
            if (UUID_HEX.matcher(f.uuid()).matches()) allow.add(f.uuid());
        }
        if (allow.isEmpty()) return null;
        String amp = fingerprint != null && AMP.matcher(fingerprint).matches() ? fingerprint : null;
        return new Ad(host, port, mc, amp, List.copyOf(allow));
    }

    // ---- the friend's side ----------------------------------------------------------------------------------------

    /** A game shown on the friend's screen: {@code joinable} is false when it runs another Minecraft version. */
    public record Shown(Game game, boolean joinable) {}

    /**
     * Rule M: of the advertisements naming this player, only hosts on this player's own friends list are shown (one
     * per host, by name). An unreadable list shows nothing. Everything else is dropped silently.
     */
    public static List<Shown> visible(List<Game> fromLobby, FriendsFile.Snapshot mine, String myMc) {
        if (fromLobby == null || mine == null || !mine.readable()) return List.of();
        List<Shown> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Game g : fromLobby) {
            if (mine.find(g.host()) == null || !seen.add(g.host())) continue;
            out.add(new Shown(g, g.mc().equals(myMc)));
        }
        out.sort((a, b) -> a.game().name().compareToIgnoreCase(b.game().name()));
        return Collections.unmodifiableList(out);
    }

    /** The one answer about any friend who is not shown, whatever the reason. */
    public static String notHosting(String name) {
        return name + " isn't hosting a game you can join right now.";
    }

    /** The second line of a shown game: its version when the friend can join, else what it runs. */
    public static String versionLine(Shown s) {
        return s.joinable() ? "Minecraft " + s.game().mc() : "Playing on " + s.game().mc();
    }

    /**
     * The address Join connects to: the host (and the port when it is not Minecraft's own), with AutoModpack's pin
     * when there is one and AutoModpack is installed: the same form as the invite, so the same approval applies.
     */
    public static String joinAddress(Game g, boolean autoModpack) {
        String a = g.port() == Invite.MINECRAFT_PORT ? g.address() : g.address() + ":" + g.port();
        return autoModpack && g.amp() != null ? a + "#amp1=" + g.amp() : a;
    }
}
