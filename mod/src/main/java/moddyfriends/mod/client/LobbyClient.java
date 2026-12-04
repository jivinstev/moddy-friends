package moddyfriends.mod.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import moddyfriends.mod.E4allBridge;
import moddyfriends.mod.HostGuard;
import moddyfriends.mod.Hosting;
import moddyfriends.mod.core.Advertiser;
import moddyfriends.mod.core.FriendsFile;
import moddyfriends.mod.core.Lobby;
import moddyfriends.mod.core.LobbySettings;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.server.IntegratedServer;

/**
 * The friends lobby, on this game (docs/LOBBY_PROTOCOL.md). One background thread makes every call; the game's own
 * thread only reads what it last found.
 *
 * <ul>
 *   <li><b>Sign-in</b>: a challenge, then Mojang's own server-join check through the game's session service (as
 *       joining a server does: the access token goes only to Mojang), then a session token, held in memory.</li>
 *   <li><b>Host</b>: while a world is open to friends through e4all and AutoModpack points at it, advertise the
 *       address to the uuids on this computer's friends list; renew each minute, again at once when the list or the
 *       address changes, withdraw when the world closes, the setting is turned off, or the game quits.</li>
 *   <li><b>Friend</b>: while the Multiplayer (or Friends) screen is open, ask which games name this player every
 *       {@value #POLL_MS} ms; rule M is applied by the screens ({@link Lobby#visible}).</li>
 * </ul>
 *
 * Failures are quiet: the friends area says "can't reach the lobby right now". No log line here names a player, an
 * address, a uuid, a token or a nonce.
 */
public final class LobbyClient {
    private LobbyClient() {}

    static final long POLL_MS = 30_000;
    private static final long TOKEN_MS = 25 * 60_000L;          // the lobby keeps one 30 minutes
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(15);

    /** What the friend's side last found. */
    public enum State { IDLE, LOOKING, OK, UNREACHABLE, OFF }

    public record Found(State state, List<Lobby.Game> games, long at) {}

    private static final URI BASE = Lobby.baseUrl(System.getProperty(Lobby.URL_PROPERTY));
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "moddyfriends-lobby");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean HOST_BUSY = new AtomicBoolean(), POLL_BUSY = new AtomicBoolean();
    private static final Advertiser ADVERTISER = new Advertiser();
    private static volatile HttpClient http;
    private static volatile String token;
    private static volatile long tokenUntil;
    private static volatile Found found = new Found(State.IDLE, List.of(), 0);
    private static volatile long nextPollAt;
    private static volatile boolean screenWasOpen;
    private static int tick;

    public static Found found() {
        return found;
    }

    /** Called once at start: the lobby's address (logged only as default or test) and the quit-time withdraw. */
    static void init() {
        if (BASE == null) {
            E4allBridge.LOG.warn("moddyfriends: lobby: the test property {} is not an allowed address; the lobby is off", Lobby.URL_PROPERTY);
            return;
        }
        if (System.getProperty(Lobby.URL_PROPERTY) != null) E4allBridge.LOG.warn("moddyfriends: lobby: TEST address in use ({})", Lobby.URL_PROPERTY);
        Runtime.getRuntime().addShutdownHook(new Thread(LobbyClient::withdrawAtQuit, "moddyfriends-lobby-quit"));
    }

    /** Every client tick; does its work once a second. */
    static void onClientTick(Minecraft mc) {
        if (BASE == null || ++tick % 20 != 0) return;
        long now = System.currentTimeMillis();
        hostTick(mc, now);
        boolean open = mc.screen instanceof JoinMultiplayerScreen || mc.screen instanceof FriendsScreen;
        if (open && !screenWasOpen) nextPollAt = 0;                // a screen just opened: look now
        screenWasOpen = open;
        if (open && now >= nextPollAt && POLL_BUSY.compareAndSet(false, true)) {
            nextPollAt = now + POLL_MS;
            if (found.state() == State.IDLE || found.state() == State.UNREACHABLE) found = new Found(State.LOOKING, found.games(), found.at());
            WORKER.execute(() -> {
                try {
                    poll(mc);
                } finally {
                    POLL_BUSY.set(false);
                }
            });
        }
    }

    // ---- the host -------------------------------------------------------------------------------------------------

    static boolean listed() {
        return LobbySettings.read(LobbySettings.path(HostGuard.friendsFile())).listed();
    }

    private static Lobby.Ad want(Minecraft mc) {
        IntegratedServer server = mc.getSingleplayerServer();
        Hosting.Session s = Hosting.currentSession();
        if (server == null || !server.isPublished() || s == null || mc.getUser().getType() != User.Type.MSA) return null;
        return Lobby.desired(listed(), s.host(), s.port(), s.fingerprint(), mcVersion(),
                FriendsFile.read(HostGuard.friendsFile()));
    }

    static String mcVersion() {
        return SharedConstants.getCurrentVersion().getName();
    }

    private static void hostTick(Minecraft mc, long now) {
        Lobby.Ad want = want(mc);
        Advertiser.Action a = ADVERTISER.next(want, now);
        if (a == Advertiser.Action.NONE || !HOST_BUSY.compareAndSet(false, true)) return;
        WORKER.execute(() -> {
            try {
                if (a == Advertiser.Action.ADVERTISE) {
                    boolean first = ADVERTISER.sent() == null;
                    if (post(mc, "advertise", t -> Lobby.advertiseBody(t, want)) != null) {
                        ADVERTISER.advertised(want, System.currentTimeMillis());
                        if (first) E4allBridge.LOG.info("moddyfriends: lobby: advertising to {} friend(s)", want.allow().size());
                    } else {
                        ADVERTISER.failed(System.currentTimeMillis());
                    }
                } else {
                    post(mc, "withdraw", Lobby::tokenBody);
                    ADVERTISER.withdrawn();
                    E4allBridge.LOG.info("moddyfriends: lobby: withdrawn");
                }
            } finally {
                HOST_BUSY.set(false);
            }
        });
    }

    /** At quit: one withdraw with the token in hand (no new sign-in), at most a few seconds. */
    private static void withdrawAtQuit() {
        String t = token;
        if (ADVERTISER.sent() == null || t == null || System.currentTimeMillis() > tokenUntil) return;
        try {
            send("withdraw", Lobby.tokenBody(t), Duration.ofSeconds(3));
            ADVERTISER.withdrawn();
        } catch (Exception e) {
            // the lobby forgets it within two minutes anyway
        }
    }

    // ---- the friend -----------------------------------------------------------------------------------------------

    private static void poll(Minecraft mc) {
        if (mc.getUser().getType() != User.Type.MSA) {
            found = new Found(State.OFF, List.of(), System.currentTimeMillis());
            return;
        }
        String body = post(mc, "games", Lobby::tokenBody);
        List<Lobby.Game> games = body == null ? null : Lobby.games(body);
        if (games == null) {
            found = new Found(State.UNREACHABLE, List.of(), System.currentTimeMillis());
        } else {
            found = new Found(State.OK, games, System.currentTimeMillis());
        }
    }

    // ---- calls ----------------------------------------------------------------------------------------------------

    /** A token-bearing call, signing in first if needed and once more if the lobby has forgotten the token. */
    private static String post(Minecraft mc, String call, java.util.function.Function<String, String> body) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String t = signedIn(mc);
            if (t == null) return null;
            try {
                Answer a = send(call, body.apply(t), CALL_TIMEOUT);
                if (a.status() == 200) return a.body();
                if (a.status() == 403) {                    // an expired or forgotten token looks like any refusal
                    token = null;
                    continue;
                }
                E4allBridge.LOG.info("moddyfriends: lobby: {} answered {}", call, a.status());
                return null;
            } catch (Exception e) {
                E4allBridge.LOG.info("moddyfriends: lobby: {} failed ({})", call, e.getClass().getSimpleName());
                return null;
            }
        }
        return null;
    }

    /** The session token, signing in when there is none: challenge, Mojang's joinServer, session. */
    private static synchronized String signedIn(Minecraft mc) {
        String t = token;
        if (t != null && System.currentTimeMillis() < tokenUntil) return t;
        token = null;
        User u = mc.getUser();
        if (u.getType() != User.Type.MSA) return null;
        try {
            Answer c = send("challenge", "{}", CALL_TIMEOUT);
            String nonce = c.status() == 200 ? Lobby.nonce(c.body()) : null;
            if (nonce == null) {
                E4allBridge.LOG.info("moddyfriends: lobby: no challenge ({})", c.status());
                return null;
            }
            // exactly what joining a server does, with the lobby's server id: the access token goes only to Mojang
            mc.getMinecraftSessionService().joinServer(u.getProfileId(), u.getAccessToken(), Lobby.serverId(nonce));
            Answer s = send("session", Lobby.sessionBody(u.getName(), nonce), CALL_TIMEOUT);
            String got = s.status() == 200 ? Lobby.token(s.body()) : null;
            if (got == null) {
                E4allBridge.LOG.info("moddyfriends: lobby: sign-in refused ({})", s.status());
                return null;
            }
            token = got;
            tokenUntil = System.currentTimeMillis() + TOKEN_MS;
            E4allBridge.LOG.info("moddyfriends: lobby: signed in");
            return got;
        } catch (Exception e) {
            E4allBridge.LOG.info("moddyfriends: lobby: sign-in failed ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    record Answer(int status, String body) {}

    private static Answer send(String call, String json, Duration timeout) throws Exception {
        HttpClient c = http;
        if (c == null) {
            c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
            http = c;
        }
        HttpRequest r = HttpRequest.newBuilder(Lobby.call(BASE, call)).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        HttpResponse<String> resp = c.send(r, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Answer(resp.statusCode(), resp.body());
    }
}
