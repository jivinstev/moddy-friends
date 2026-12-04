package moddyfriends.mod.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The session address a host gives friends, and the parts of it AutoModpack needs. Minecraft-free.
 *
 * <ul>
 *   <li>e4all assigns a domain each time the host opens to LAN (sometimes {@code host:port}).</li>
 *   <li>AutoModpack is told to advertise that host and port ({@link Endpoint}).</li>
 *   <li>The invite friends copy is {@code domain#amp1=<fingerprint>}: AutoModpack on the friend's game then trusts
 *       the host's modpack certificate without asking (its own pinned-address form).</li>
 * </ul>
 */
public final class Invite {
    private Invite() {}

    public static final int MINECRAFT_PORT = 25565;
    private static final Pattern HOST = Pattern.compile("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+");
    private static final Pattern FINGERPRINT = Pattern.compile("(?<![0-9a-fA-F])((?:[0-9a-fA-F]{2}[:]?){31}[0-9a-fA-F]{2})(?![0-9a-fA-F])");

    public record Endpoint(String host, int port) {
        /** As a player types it: the port only when it is not Minecraft's own. */
        public String address() {
            return port == MINECRAFT_PORT ? host : host + ":" + port;
        }
    }

    /** e4all's assigned domain as a host and port; null when it is not a plain host name. */
    public static Endpoint endpoint(String assigned) {
        if (assigned == null) return null;
        String d = assigned.trim().toLowerCase(Locale.ROOT);
        int port = MINECRAFT_PORT;
        int colon = d.lastIndexOf(':');
        if (colon > 0) {
            try {
                port = Integer.parseInt(d.substring(colon + 1));
            } catch (NumberFormatException e) {
                return null;
            }
            if (port < 1 || port > 65535) return null;
            d = d.substring(0, colon);
        }
        if (d.endsWith(".")) d = d.substring(0, d.length() - 1);
        if (d.length() > 253 || !HOST.matcher(d).matches()) return null;
        return new Endpoint(d, port);
    }

    /** 64 lowercase hex (colons dropped), or null when it is not a SHA-256 fingerprint. */
    public static String fingerprint(String s) {
        if (s == null) return null;
        String f = s.trim().replace(":", "").toLowerCase(Locale.ROOT);
        return f.matches("[0-9a-f]{64}") ? f : null;
    }

    /** The first SHA-256 fingerprint in a line of text (AutoModpack's own "Certificate fingerprint ..." reply). */
    public static String findFingerprint(String text) {
        if (text == null) return null;
        Matcher m = FINGERPRINT.matcher(text);
        return m.find() ? fingerprint(m.group(1)) : null;
    }

    /** What friends copy: the address, plus AutoModpack's pin when there is one. */
    public static String text(Endpoint e, String fingerprint) {
        String fp = fingerprint(fingerprint);
        return fp == null ? e.address() : e.address() + "#amp1=" + fp;
    }
}
