package moddyfriends;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The invitation, formats v1 and v2 (docs/DECISIONS.md, "Invitation format"): the contract with the website, the same
 * rules as moddy_friends/invite.py.
 *
 * <pre>https://www.moddythewishwatch.com/friends/join#i=&lt;code&gt;</pre>
 *
 * &lt;code&gt; is the unpadded base64url encoding of a UTF-8 JSON object: at most 1024 characters for v1, 8192 for v2. v2 is
 * v1 plus {@code mods}, the Modrinth version ids of the host's other mods (F12); a host with none gets a v1 code. An
 * invitation is untrusted
 * input: every field is checked against a pattern, an enum or the bundle it names, and nothing in it is ever used as a
 * URL, a path or a command. Checking is two steps: {@link #decode} (the shape) and {@link #checkAgainstBundle}.
 */
public final class Invite {
    public static final String JOIN_URL = "https://www.moddythewishwatch.com/friends/join#i=";
    public static final int MAX_CODE = 8192;           // any code (v2's limit)
    public static final int MAX_CODE_V1 = 1024;        // a v1 code
    public static final int MAX_MODS = 300;
    public static final List<String> WORLDS = List.of("isle", "arena");

    public static final Pattern NAME_RE = Pattern.compile("[A-Za-z0-9_]{3,16}");
    public static final Pattern UUID_RE = Pattern.compile("[0-9a-f]{32}");
    public static final Pattern NEO_RE = Pattern.compile("[0-9]+(\\.[0-9]+){2,3}(-beta)?");
    public static final Pattern BUNDLE_RE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}\\.[0-9]+");
    public static final Pattern MODDY_RE = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+");
    public static final Pattern CODE_RE = Pattern.compile("[A-Za-z0-9_-]+");
    public static final Pattern MOD_ID_RE = Pattern.compile("[A-Za-z0-9]{8}");       // a Modrinth version id
    public static final Pattern MC_RE = Pattern.compile("[0-9]+(\\.[0-9]+)+");
    public static final String FLOOR = "1.21.1";       // the oldest Minecraft any bundle considers

    /** A checked invitation. */
    public static final class Invitation {
        public final String hostName, hostUuid, mc, neo, bundle, moddy;
        public final List<String> worlds;
        /** The host's other mods (Modrinth version ids, sorted); empty for a v1 invitation. */
        public final List<String> mods;

        public Invitation(String hostName, String hostUuid, String mc, String neo, String bundle, String moddy,
                          List<String> worlds) {
            this(hostName, hostUuid, mc, neo, bundle, moddy, worlds, List.of());
        }

        public Invitation(String hostName, String hostUuid, String mc, String neo, String bundle, String moddy,
                          List<String> worlds, List<String> mods) {
            this.hostName = hostName;
            this.hostUuid = hostUuid;
            this.mc = mc;
            this.neo = neo;
            this.bundle = bundle;
            this.moddy = moddy;
            this.worlds = List.copyOf(worlds);
            this.mods = List.copyOf(mods == null ? List.of() : mods);
        }

        /** The format: 2 when it lists mods, else 1. */
        public int version() {
            return mods.isEmpty() ? 1 : 2;
        }

        /** In the order Python's decode() builds it (and `invite --decode` prints it). */
        public Map<String, Object> toMap() {
            Map<String, Object> m = Json.obj("v", (long) version(), "host", Json.obj("name", hostName, "uuid", hostUuid), "mc", mc,
                    "neo", neo, "bundle", bundle, "moddy", moddy, "worlds", new ArrayList<Object>(worlds));
            if (!mods.isEmpty()) m.put("mods", new ArrayList<Object>(mods));
            return m;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Invitation && toMap().equals(((Invitation) o).toMap());
        }

        @Override
        public int hashCode() {
            return toMap().hashCode();
        }

        @Override
        public String toString() {
            return Json.compact(toMap());
        }
    }

    private Invite() {}

    /** The code from what a player pasted: the code, or the whole link (only the part after `#i=` is read). */
    public static String codeFrom(String text) {
        String t = text == null ? "" : pyStrip(text);
        int k = t.indexOf("#i=");
        if (k >= 0) t = t.substring(k + 3);
        return t;
    }

    /** Python's str.strip(): every whitespace character at either end. */
    static String pyStrip(String s) {
        int a = 0, b = s.length();
        while (a < b && isPySpace(s.charAt(a))) a++;
        while (b > a && isPySpace(s.charAt(b - 1))) b--;
        return s.substring(a, b);
    }

    static boolean isPySpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || (c >= 0x1c && c <= 0x1f) || c == 0x85;
    }

    public static boolean neoFits(Object neo) {
        return neo instanceof String && NEO_RE.matcher((String) neo).matches();
    }

    public static String encode(Invitation inv) {
        String raw = Json.compact(inv.toMap());
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        decode(code);       // the same rules both ways: never hand out a code the installer itself would refuse
        return code;
    }

    public static String link(String code) {
        return JOIN_URL + code;
    }

    /** Code (or link) -> the invitation, checked for shape. */
    public static Invitation decode(String text) {
        String code = codeFrom(text);
        if (code.isEmpty()) throw new Refuse.BadInvite("no invitation code given");
        int n = code.codePointCount(0, code.length());
        if (n > MAX_CODE)
            throw new Refuse.BadInvite("the invitation code is " + n + " characters long; an invitation is at most " + MAX_CODE);
        if (!CODE_RE.matcher(code).matches())
            throw new Refuse.BadInvite("the invitation code has characters an invitation never has (copy the whole code, or the whole link)");
        if (code.length() % 4 == 1)
            throw new Refuse.BadInvite("the invitation code is cut short (copy the whole code, or the whole link)");
        Object parsed;
        try {
            byte[] raw = Base64.getUrlDecoder().decode(code);
            String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
            parsed = Json.parse(json, true);
        } catch (Json.JsonError e) {
            if (e.duplicate) throw new Refuse.BadInvite("the invitation names " + Json.repr(e.key) + " twice");
            throw notACode();
        } catch (IllegalArgumentException | CharacterCodingException | StackOverflowError e) {
            throw notACode();
        }
        Map<String, Object> d = Json.map(parsed);
        if (d == null) throw new Refuse.BadInvite("this is not an invitation");
        if (!d.containsKey("v")) throw new Refuse.BadInvite("this is not an invitation (it has no format version)");
        Object v = d.get("v");
        if (!Long.valueOf(1).equals(v) && !Long.valueOf(2).equals(v))
            throw new Refuse.BadInvite("this invitation needs a newer installer");
        if (Long.valueOf(1).equals(v) && n > MAX_CODE_V1)
            throw new Refuse.BadInvite("the invitation code is " + n + " characters long; an invitation of format 1 is at most "
                    + MAX_CODE_V1);
        Map<String, Object> host = Json.map(d.get("host"));
        if (host == null) throw new Refuse.BadInvite("the invitation names no host");
        String name = Json.str(host.get("name")), uuid = Json.str(host.get("uuid"));
        if (name == null || !NAME_RE.matcher(name).matches())
            throw new Refuse.BadInvite("the invitation's host name is not a Java Edition name (3-16 letters, digits or _)");
        if (uuid == null || !UUID_RE.matcher(uuid).matches())
            throw new Refuse.BadInvite("the invitation's host id is not a Java account id (32 lowercase hex digits)");
        String mc = Json.str(d.get("mc"));
        if (mc == null || mc.isEmpty() || mc.length() > 16 || !MC_RE.matcher(mc).matches())
            throw new Refuse.BadInvite("the invitation names no Minecraft version");
        Object neo = d.get("neo");
        if (!neoFits(neo)) throw new Refuse.BadInvite("the invitation's NeoForge version is not one an invitation can name");
        String bundle = Json.str(d.get("bundle"));
        if (bundle == null || !BUNDLE_RE.matcher(bundle).matches())
            throw new Refuse.BadInvite("the invitation's bundle id is not a bundle id");
        if (!d.containsKey("moddy")) throw new Refuse.BadInvite("the invitation does not say whether Moddy is in it");
        Object moddy = d.get("moddy");
        if (moddy != null && !(moddy instanceof String && MODDY_RE.matcher((String) moddy).matches()))
            throw new Refuse.BadInvite("the invitation's Moddy version is not a version");
        Object w = d.containsKey("worlds") ? d.get("worlds") : new ArrayList<>();
        List<Object> worlds = Json.list(w);
        if (worlds == null || worlds.stream().anyMatch(x -> !(x instanceof String)))
            throw new Refuse.BadInvite("the invitation's worlds are not a list of world names");
        if (worlds.stream().anyMatch(x -> !WORLDS.contains(x)))
            throw new Refuse.BadInvite("the invitation names a world this installer does not know (it knows "
                    + String.join(", ", WORLDS) + ")");
        if (new HashSet<>(worlds).size() != worlds.size()) throw new Refuse.BadInvite("the invitation names a world twice");
        if (!worlds.isEmpty() && moddy == null) throw new Refuse.BadInvite("the invitation names Moddy worlds without Moddy");
        List<String> ordered = new ArrayList<>();
        for (String x : WORLDS) if (worlds.contains(x)) ordered.add(x);
        List<String> mods = Long.valueOf(2).equals(v) ? checkMods(d.get("mods")) : List.of();
        return new Invitation(name, uuid, mc, (String) neo, bundle, (String) moddy, ordered, mods);
    }

    /** v2's {@code mods}: 1 to 300 Modrinth version ids, each exactly 8 letters or digits, sorted, no repeats. */
    static List<String> checkMods(Object o) {
        List<Object> l = Json.list(o);
        if (l == null || l.stream().anyMatch(x -> !(x instanceof String)))
            throw new Refuse.BadInvite("the invitation's mods are not a list of Modrinth version ids");
        if (l.isEmpty()) throw new Refuse.BadInvite("the invitation's mod list is empty (an invitation without mods is format 1)");
        if (l.size() > MAX_MODS)
            throw new Refuse.BadInvite("the invitation lists " + l.size() + " mods; an invitation lists at most " + MAX_MODS);
        List<String> out = new ArrayList<>();
        for (Object x : l) {
            if (!MOD_ID_RE.matcher((String) x).matches())
                throw new Refuse.BadInvite("the invitation names a mod that is not a Modrinth version id (8 letters or digits)");
            out.add((String) x);
        }
        if (new HashSet<>(out).size() != out.size()) throw new Refuse.BadInvite("the invitation names a mod twice");
        List<String> sorted = new ArrayList<>(out);
        java.util.Collections.sort(sorted);
        if (!sorted.equals(out)) throw new Refuse.BadInvite("the invitation's mods are not in order (a changed invitation?)");
        return out;
    }

    private static Refuse.BadInvite notACode() {
        return new Refuse.BadInvite("this is not an invitation code (it does not decode); copy the whole code, or the whole link");
    }

    /** The rules that need the bundle: mc listed, neo the one it lists, moddy a release it pins, worlds pinned. */
    public static void checkAgainstBundle(Invitation inv, Map<String, Object> bundle) {
        Map<String, Object> vs = Json.map(bundle.get("versions"));
        String id = (String) bundle.get("id");
        if (!vs.containsKey(inv.mc) && Bundle.isBetaOnly(bundle, inv.mc))
            throw new Refuse.BadInvite(Bundle.betaOnlyLine(inv.mc));
        if (!vs.containsKey(inv.mc))
            throw new Refuse.BadInvite("Minecraft " + inv.mc + " is not supported: " + whyUnsupported(bundle, inv.mc)
                    + ". Bundle " + id + " covers " + String.join(", ", sortedMc(vs.keySet())));
        Map<String, Object> v = Json.map(vs.get(inv.mc));
        if (!inv.neo.equals(v.get("neoforge")))
            throw new Refuse.BadInvite("bundle " + id + " pins NeoForge " + v.get("neoforge") + " for Minecraft " + inv.mc
                    + ", not " + inv.neo);
        if (inv.moddy != null) {
            if (moddyRelease(bundle, inv.mc, inv.moddy) == null)
                throw new Refuse.BadInvite("Moddy " + inv.moddy + " is not a Moddy release bundle " + id
                        + " pins for Minecraft " + inv.mc);
            for (String w : inv.worlds) {
                if (worldRelease(bundle, inv.mc, w) == null)
                    throw new Refuse.BadInvite("bundle " + id + " pins no Moddy Worlds " + w + " for Minecraft " + inv.mc);
                String need = worldNeedsNewer(bundle, inv.mc, w, inv.moddy);
                if (need != null)
                    throw new Refuse.BadInvite("Moddy Worlds " + w + " " + worldRelease(bundle, inv.mc, w).get("version")
                            + " needs Moddy " + need + " or newer, and this invitation has Moddy " + inv.moddy
                            + ": the game would refuse to start");
            }
        }
    }

    /** Why the bundle does not cover Minecraft {@code mc}, in words for a player. */
    public static String whyUnsupported(Map<String, Object> bundle, String mc) {
        String r = Json.str(Json.mapOrEmpty(bundle, "unsupported").get(mc));
        if (r != null && !r.isEmpty()) return r.endsWith("for NeoForge") ? r + " " + mc : r;
        if (mc != null && MC_RE.matcher(mc).matches() && compareMc(mc, FLOOR) < 0)
            return "Minecraft before " + FLOOR + " is not supported";
        return "not in this bundle (a newer installer may support it)";
    }

    /** Compares dotted version numbers numerically (Python: lists/tuples of ints). */
    public static int compareMc(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int k = 0; k < Math.min(x.length, y.length); k++) {
            int c = new java.math.BigInteger(x[k]).compareTo(new java.math.BigInteger(y[k]));
            if (c != 0) return c;
        }
        return Integer.compare(x.length, y.length);
    }

    public static final Comparator<String> MC_ORDER = Invite::compareMc;

    public static List<String> sortedMc(java.util.Collection<String> vs) {
        List<String> l = new ArrayList<>(vs);
        l.sort(MC_ORDER);
        return l;
    }

    public static Map<String, Object> moddyRelease(Map<String, Object> bundle, String mc, String version) {
        Map<String, Object> v = Json.mapOrEmpty(Json.map(bundle.get("versions")), mc);
        Map<String, Object> m = Json.mapOrEmpty(v, "moddy");
        for (String kind : List.of("release", "prerelease", "unknown")) {
            Map<String, Object> r = Json.map(m.get(kind));
            if (r != null && !r.isEmpty() && version.equals(r.get("version"))) return r;
        }
        return null;
    }

    /** The Moddy version world {@code world} needs when {@code moddy} is older, else null. */
    public static String worldNeedsNewer(Map<String, Object> bundle, String mc, String world, String moddy) {
        Map<String, Object> w = worldRelease(bundle, mc, world);
        String need = w == null ? null : Json.str(w.get("requires_core"));
        return need != null && !need.isEmpty() && moddy != null && !moddy.isEmpty() && compareMc(moddy, need) < 0 ? need : null;
    }

    /** The world's full release; else the pin whose full/pre-release flag the pin run could not read. */
    public static Map<String, Object> worldRelease(Map<String, Object> bundle, String mc, String world) {
        Map<String, Object> v = Json.mapOrEmpty(Json.map(bundle.get("versions")), mc);
        Map<String, Object> w = Json.mapOrEmpty(Json.mapOrEmpty(v, "worlds"), world);
        Map<String, Object> r = Json.map(w.get("release"));
        if (r != null && !r.isEmpty()) return r;
        Map<String, Object> u = Json.map(w.get("unknown"));
        return u != null && !u.isEmpty() ? u : null;
    }
}
