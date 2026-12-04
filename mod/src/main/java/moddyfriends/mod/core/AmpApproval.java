package moddyfriends.mod.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * On a friend's game: an invite ({@code domain#amp1=<fingerprint>}) used for the host's NEXT session (a new e4all
 * domain) is let through AutoModpack without its "New server address: Refuse / Allow" screen, when, and only when,
 * the friend's copy of the host's pack is pinned to the same certificate the invite names. Minecraft-free and
 * AutoModpack-free: it reads and writes the text of AutoModpack's own two kinds of state file, never its code.
 *
 * <p>The files (AutoModpack 5's data root, written by AutoModpack as pretty JSON):
 * <ul>
 *   <li>{@code known-hosts.json}: {@code {"hosts": {"<host>:<port>": {"fingerprint": "<64 hex>", "reason": "..."}}}}
 *       (an old entry may be a bare fingerprint string). The certificate pin of each Minecraft address.</li>
 *   <li>{@code packs/<id>/connection.json}: {@code {"connection": {"origin": "<host>:<port>", "endpoint": ...,
 *       "connectionMode": ..., "approvedOrigins": [...]}, "secrets": {...}}}. The addresses the player allowed to
 *       serve that pack; a join from any other address shows the screen.</li>
 * </ul>
 *
 * <p>The rule, for an invite with origin O and fingerprint F:
 * <ol>
 *   <li>No fingerprint in the address, or a malformed one: nothing.</li>
 *   <li>known-hosts already pins O to another certificate: nothing at all (AutoModpack's own mismatch screen stands).</li>
 *   <li>known-hosts has no pin for O: O is pinned to F, reason {@code ADDRESS_PIN}. That is what AutoModpack itself
 *       does when a player adds a server with a pinned address; unlike AutoModpack, an existing pin is never
 *       replaced. AutoModpack still checks, at this join, that O presents F (the address carries the pin).</li>
 *   <li>Each pack whose stored origin is pinned (known-hosts) to exactly F gets O added to its approved origins. A
 *       pack pinned to anything else, or with no pin, or whose file does not read, is left as it is.</li>
 * </ol>
 * A damaged known-hosts file stops everything; a damaged pack file stops only that pack. Nothing is ever removed.
 */
public final class AmpApproval {
    private AmpApproval() {}

    /** The invite's Minecraft address (as AutoModpack keys it, {@code host:port}) and its certificate fingerprint. */
    public record Pin(String origin, String fingerprint) {}

    /**
     * What to write: the new known-hosts text (null: unchanged), and each pack's new connection text by pack id.
     * {@code notes} say, in a line each, what was decided (for the log).
     */
    public record Plan(String knownHosts, Map<String, String> connections, List<String> notes) {
        public boolean changesNothing() {
            return knownHosts == null && connections.isEmpty();
        }
    }

    /** The pin in a typed or pasted address, or null when it carries no (or a malformed) AutoModpack pin. */
    public static Pin fromAddress(String raw) {
        if (raw == null) return null;
        String[] parts = raw.split("#", -1);
        if (parts.length < 2) return null;
        String fp = null;
        for (int k = 1; k < parts.length; k++) {
            String seg = parts[k];
            int eq = seg.indexOf('=');
            String key = eq < 0 ? seg : seg.substring(0, eq);
            if (!key.equalsIgnoreCase("amp1")) continue;              // another mod's segment: not ours
            if (fp != null || eq < 0) return null;                     // twice, or no value: malformed
            fp = Invite.fingerprint(seg.substring(eq + 1));
            if (fp == null) return null;
        }
        if (fp == null) return null;
        Invite.Endpoint e = Invite.endpoint(parts[0].trim());
        if (e == null) return null;
        return new Pin(e.host() + ":" + e.port(), fp);
    }

    /**
     * The plan for one join. {@code knownHostsText} is null when the file does not exist; {@code connectionTexts}
     * maps each pack id to its connection file's text (a pack with no file is simply absent).
     */
    public static Plan plan(Pin pin, String knownHostsText, Map<String, String> connectionTexts) {
        List<String> notes = new ArrayList<>();
        Map<String, String> writes = new LinkedHashMap<>();
        if (pin == null) return new Plan(null, writes, List.of("no AutoModpack pin in the address: nothing to do"));
        Map<String, Object> known;
        try {
            known = knownHostsText == null ? new LinkedHashMap<>() : object(Json.parse(knownHostsText));
        } catch (IllegalArgumentException e) {
            return new Plan(null, writes, List.of("known-hosts does not read (" + e.getMessage() + "): nothing changed"));
        }
        if (known == null) return new Plan(null, writes, List.of("known-hosts is not a JSON object: nothing changed"));
        Object hostsRaw = known.get("hosts");
        if (hostsRaw != null && object(hostsRaw) == null) {
            return new Plan(null, writes, List.of("known-hosts has no hosts map: nothing changed"));
        }
        Map<String, Object> hosts = hostsRaw == null ? new LinkedHashMap<>() : object(hostsRaw);
        Map<String, String> pins = new LinkedHashMap<>();
        for (Map.Entry<String, Object> h : hosts.entrySet()) {
            String fp = entryFingerprint(h.getValue());
            if (fp != null) pins.put(h.getKey(), fp);
        }
        String newKnown = null;
        if (hosts.containsKey(pin.origin())) {
            String have = pins.get(pin.origin());
            if (!pin.fingerprint().equals(have)) {
                return new Plan(null, writes, List.of(pin.origin() + " is already pinned to another certificate: nothing changed"));
            }
            notes.add(pin.origin() + " is already pinned to the invite's certificate");
        } else {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("fingerprint", pin.fingerprint());
            entry.put("reason", "ADDRESS_PIN");
            hosts.put(pin.origin(), entry);
            known.put("hosts", hosts);
            pins.put(pin.origin(), pin.fingerprint());
            newKnown = write(known);
            notes.add(pin.origin() + " pinned to the invite's certificate (as adding the server would)");
        }
        for (Map.Entry<String, String> p : new java.util.TreeMap<>(connectionTexts).entrySet()) {
            String id = p.getKey();
            Map<String, Object> rec;
            try {
                rec = object(Json.parse(p.getValue()));
            } catch (IllegalArgumentException e) {
                notes.add("pack " + id + ": its connection file does not read; left as it is");
                continue;
            }
            Map<String, Object> conn = rec == null ? null : object(rec.get("connection"));
            String origin = conn == null || !(conn.get("origin") instanceof String s) ? null : s;
            if (origin == null) {
                notes.add("pack " + id + ": no stored address; left as it is");
                continue;
            }
            String packPin = pins.get(origin);
            if (!pin.fingerprint().equals(packPin)) {
                notes.add("pack " + id + ": " + (packPin == null ? "no certificate pin" : "pinned to another certificate")
                        + " for " + origin + "; left as it is");
                continue;
            }
            Object approvedRaw = conn.get("approvedOrigins");
            if (approvedRaw != null && !(approvedRaw instanceof List)) {
                notes.add("pack " + id + ": approvedOrigins is not a list; left as it is");
                continue;
            }
            List<Object> approved = approvedRaw == null ? new ArrayList<>() : new ArrayList<>((List<?>) approvedRaw);
            if (approved.contains(pin.origin())) {
                notes.add("pack " + id + ": " + pin.origin() + " already approved");
                continue;
            }
            if (approved.isEmpty()) approved.add(origin);       // AutoModpack keeps a pack's own origin approved
            approved.add(pin.origin());
            conn.put("approvedOrigins", approved);
            writes.put(id, write(rec));
            notes.add("pack " + id + ": " + pin.origin() + " approved (same certificate as " + origin + ")");
        }
        return new Plan(newKnown, writes, notes);
    }

    private static String entryFingerprint(Object v) {
        if (v instanceof String s) return Invite.fingerprint(s);
        Map<String, Object> m = object(v);
        return m != null && m.get("fingerprint") instanceof String s ? Invite.fingerprint(s) : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    /** JSON as AutoModpack's own writer lays it out (two-space indent), ending without a newline. */
    static String write(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 0);
        return b.toString();
    }

    private static void write(StringBuilder b, Object v, int depth) {
        String pad = "  ".repeat(depth + 1);
        if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) {
                b.append("{}");
                return;
            }
            b.append("{\n");
            int k = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                b.append(pad).append(Json.quote(String.valueOf(e.getKey()))).append(": ");
                write(b, e.getValue(), depth + 1);
                b.append(++k < m.size() ? ",\n" : "\n");
            }
            b.append("  ".repeat(depth)).append('}');
        } else if (v instanceof List<?> l) {
            if (l.isEmpty()) {
                b.append("[]");
                return;
            }
            b.append("[\n");
            for (int k = 0; k < l.size(); k++) {
                b.append(pad);
                write(b, l.get(k), depth + 1);
                b.append(k + 1 < l.size() ? ",\n" : "\n");
            }
            b.append("  ".repeat(depth)).append(']');
        } else if (v instanceof String s) {
            b.append(Json.quote(s));
        } else if (v == null) {
            b.append("null");
        } else if (v instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) throw new IllegalArgumentException("not a JSON number");
            b.append(d);
        } else {
            b.append(v);                                            // Long, Boolean
        }
    }
}
