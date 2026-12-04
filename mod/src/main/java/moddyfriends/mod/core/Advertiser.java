package moddyfriends.mod.core;

/**
 * When the host's game talks to the lobby (docs/LOBBY_PROTOCOL.md, "The host's side"): advertise as soon as there is
 * something to advertise, again whenever it changes (a new address, a changed friends list), renew every
 * {@value #RENEW_MS} ms while it stands, and withdraw once there is nothing to advertise. A failed call is retried
 * after a pause that doubles up to {@value #MAX_BACKOFF_MS} ms. Minecraft-free and clock-free (the caller passes the
 * time), so every rule is a unit test.
 */
public final class Advertiser {
    public static final long RENEW_MS = 60_000;
    public static final long FIRST_BACKOFF_MS = 5_000;
    public static final long MAX_BACKOFF_MS = 60_000;

    public enum Action { NONE, ADVERTISE, WITHDRAW }

    private Lobby.Ad sent;          // what the lobby holds now, as far as this game knows
    private long sentAt;
    private long retryAt;
    private long backoff = FIRST_BACKOFF_MS;

    /** What to do now, given what should be advertised ({@code want}, null for nothing). */
    public synchronized Action next(Lobby.Ad want, long now) {
        if (now < retryAt) return Action.NONE;
        if (want == null) return sent == null ? Action.NONE : Action.WITHDRAW;
        if (!want.equals(sent)) return Action.ADVERTISE;
        return now - sentAt >= RENEW_MS ? Action.ADVERTISE : Action.NONE;
    }

    public synchronized void advertised(Lobby.Ad ad, long now) {
        sent = ad;
        sentAt = now;
        retryAt = 0;
        backoff = FIRST_BACKOFF_MS;
    }

    /**
     * A withdraw was sent, or could not be: either way this game no longer counts on an advertisement (the lobby lets
     * one it was not told about expire within two minutes).
     */
    public synchronized void withdrawn() {
        sent = null;
        retryAt = 0;
        backoff = FIRST_BACKOFF_MS;
    }

    /** An advertise failed: keep what the lobby had and try again later. */
    public synchronized void failed(long now) {
        retryAt = now + backoff;
        backoff = Math.min(MAX_BACKOFF_MS, backoff * 2);
    }

    public synchronized Lobby.Ad sent() {
        return sent;
    }
}
