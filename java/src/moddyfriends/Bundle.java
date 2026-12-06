package moddyfriends;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pinned multiplayer bundle (moddy_friends/bundle.py): one file per pin run, covering every supported Minecraft
 * version. The same schema, the same checks, the same canonical form. Every URL is checked against the providers this
 * installer trusts, whatever the file says.
 */
public final class Bundle {
    public static final long SCHEMA = 1;
    public static final String FRIENDS_REPO = "jivinstev/moddy-friends";
    /**
     * The rolling release every bundle is published on (F27): current.json (the bundle host and Just Moddy install from)
     * and bundle-&lt;id&gt;.json for every bundle ever published. Plain github.com downloads, never the API (its 60 requests
     * an hour per address would refuse players).
     */
    public static final String BUNDLES_TAG = "bundles";
    public static final String DOWNLOADS = "https://github.com/" + FRIENDS_REPO + "/releases/download/" + BUNDLES_TAG + "/";
    public static final String CURRENT_URL = DOWNLOADS + "current.json";
    /** Where a player gets the newest installer (F27: a bundle newer than this installer reads). */
    public static final String INSTALLER_PAGE = "www.moddythewishwatch.com/friends";
    public static final List<String> TRUSTED_REPOS = List.of("jivinstev/ModdyTheWishWatch", "jivinstev/Moddy-Worlds");
    public static final Pattern MODRINTH_URL = Pattern.compile(
            "https://cdn\\.modrinth\\.com/data/[A-Za-z0-9]{8}/versions/[A-Za-z0-9]{8}/[A-Za-z0-9._+%-]+");
    public static final Pattern GITHUB_URL = Pattern.compile(
            "https://github\\.com/([\\w.-]+/[\\w.-]+)/releases/download/([\\w.+-]+)/([\\w.%+-]+)",
            Pattern.UNICODE_CHARACTER_CLASS);
    public static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    public static final Pattern SHA512 = Pattern.compile("[0-9a-f]{128}");
    public static final List<String> CHANNELS = List.of("release", "beta");
    public static final List<String> SLOTS = List.of("release", "prerelease", "unknown");
    public static final List<String> SHA_SOURCES = List.of("github-digest", "sha256sums", "computed");
    public static final List<String> REQUIRED_MODS = List.of("voicechat");
    /** One of them, enabled: Essential in the bundles up to 2026-12-02.2 (F2), e4all after (F13). */
    public static final List<String> TRANSPORTS = List.of("essential", "e4all");
    static final Pattern JAR_NAME = Pattern.compile("[\\w.+-]+\\.jar", Pattern.UNICODE_CHARACTER_CLASS);
    static final Pattern REASON = Pattern.compile("[A-Za-z0-9 .,;:()'+-]{3,120}");
    /** The reason an interim bundle gives (F21): the one kind of bundle that may pin a pre-release. */
    static final Pattern INTERIM = Pattern.compile("[A-Za-z0-9 .,;:()'#/+-]{3,200}");

    private Bundle() {}

    public static Pattern hex(String algo) {
        return "sha512".equals(algo) ? SHA512 : SHA256;
    }

    private static void need(boolean cond, String where, String what) {
        if (!cond) throw new Refuse.BadBundle("bundle " + where + ": " + what);
    }

    private static boolean full(Pattern p, Object s) {
        return s instanceof String && p.matcher((String) s).matches();
    }

    private static boolean positiveInt(Object o) {
        return o instanceof Long && (Long) o > 0;
    }

    private static void checkGithubPin(Object o, String where, String repo) {
        Map<String, Object> p = Json.map(o);
        need(p != null, where, "not an object");
        for (String k : List.of("version", "tag", "asset", "url", "sha256"))
            need(p.get(k) instanceof String, where, "no " + k);
        need(positiveInt(p.get("size")), where, "no size");
        need(full(SHA256, p.get("sha256")), where, "sha256 is not 64 hex digits");
        Matcher m = GITHUB_URL.matcher((String) p.get("url"));
        boolean ok = m.matches();
        need(ok && m.group(1).equals(repo) && TRUSTED_REPOS.contains(repo), where, "url is not a release asset of " + repo);
        need(m.group(2).equals(p.get("tag")) && unquote(m.group(3)).equals(p.get("asset")), where,
                "url does not match tag and asset");
        need(full(Invite.MODDY_RE, p.get("version")), where, "version is not X.Y.Z");
        Object src = p.containsKey("sha256_source") ? p.get("sha256_source") : "github-digest";
        need(SHA_SOURCES.contains(src), where, "sha256_source is not one this installer knows");
        if (p.containsKey("requires_core")) {
            Object rc = p.get("requires_core");
            need(rc == null || full(Invite.MODDY_RE, rc instanceof String ? rc : String.valueOf(rc)), where, "bad requires_core");
        }
    }

    /**
     * The jar of Moddy or a Moddy World is named for its mod id ({@code <id>-<version>+mc<mc>.jar}): the host's
     * AutoModpack leaves {@code mods/<id>-*.jar} out of the friends' pack and every player pins {@code <id>}
     * (Configs.excludeGlobs, pinIds; F29), so a jar under another name would reach friends through the pack.
     */
    private static void checkModJar(Object o, String where, String id) {
        Object asset = Json.map(o).get("asset");
        need(asset instanceof String && ((String) asset).startsWith(id + "-"), where, "asset is not named " + id + "-<version>");
    }

    /**
     * A pin of mod {@code key} from this repository's own releases (Moddy Friends) for Minecraft {@code mc}: a release
     * asset of the repository at the tag &lt;key&gt;-&lt;version_number&gt;-mc&lt;mc&gt; (Port CI's naming); a pre-release only in an
     * interim bundle (F21).
     */
    private static void checkGithubModPin(Map<String, Object> p, String where, String repo, Map<String, Object> b,
                                          String key, String mc) {
        Matcher m = GITHUB_URL.matcher((String) p.get("url"));
        boolean ok = m.matches();
        need(ok && m.group(1).equals(repo) && FRIENDS_REPO.equals(repo), where, "url is not a release asset of " + FRIENDS_REPO);
        need(m.group(2).equals(p.get("tag")) && unquote(m.group(3)).equals(p.get("filename")), where,
                "url does not match tag and filename");
        String ver = (String) p.get("version_number");
        need(full(Invite.MODDY_RE, ver) && p.get("tag").equals(key + "-" + ver + "-mc" + mc), where,
                "version_number is not X.Y.Z, or the tag is not " + key + "-<version_number>-mc" + mc);
        need(p.get("prerelease") instanceof Boolean, where, "prerelease is not true/false");
        need(!Boolean.TRUE.equals(p.get("prerelease")) || b.get("interim") instanceof String, where,
                "a pre-release is pinned, and the bundle is not an interim one (no `interim`)");
    }

    /** Python's urllib.parse.unquote: %XX decoded as UTF-8, a '+' left alone. */
    static String unquote(String s) {
        return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    /** Refuses anything off the schema. -> b. */
    public static Map<String, Object> validate(Object o) {
        Map<String, Object> b = Json.map(o);
        need(b != null, "", "not an object");
        if (b.get("schema") instanceof Long && (Long) b.get("schema") > SCHEMA)
            throw new Refuse.BadBundle(newerSchemaLine(b.get("schema")));
        need(Long.valueOf(SCHEMA).equals(b.get("schema")), "", "schema " + pyRepr(b.get("schema")) + ", this installer reads " + SCHEMA);
        need(full(Invite.BUNDLE_RE, b.get("id")), "", "id is not YYYY-MM-DD.N");
        Map<String, Object> repos = Json.map(b.get("repositories"));
        need(repos != null && TRUSTED_REPOS.contains(repos.get("moddy")) && TRUSTED_REPOS.contains(repos.get("worlds")),
                "repositories", "not the repositories this installer trusts");
        Map<String, Object> mods = Json.map(b.get("mods"));
        need(mods != null, "mods", "not an object");
        for (String k : REQUIRED_MODS) {
            Map<String, Object> m = Json.map(mods.get(k));
            need(mods.containsKey(k) && m != null && Boolean.TRUE.equals(m.getOrDefault("enabled", true)), "mods." + k,
                    "missing or disabled");
        }
        int transports = 0;
        for (String k : TRANSPORTS) {
            Map<String, Object> m = Json.map(mods.get(k));
            if (m != null && Boolean.TRUE.equals(m.getOrDefault("enabled", true))) transports++;
        }
        need(transports == 1, "mods", "not exactly one transport (essential or e4all)");
        for (Map.Entry<String, Object> e : mods.entrySet()) {
            String k = e.getKey();
            Map<String, Object> m = Json.map(e.getValue());
            need(k.matches("[a-z0-9_]+") && m != null, "mods." + k, "bad entry");
            need(m.get("name") instanceof String, "mods." + k, "no name");
            need((m.get("modrinth") instanceof String) != m.containsKey("github"), "mods." + k,
                    "not one provider (modrinth or github)");
            need(FRIENDS_REPO.equals(m.getOrDefault("github", FRIENDS_REPO)), "mods." + k,
                    "github is not this installer's repository");
            Object en = m.getOrDefault("enabled", true);
            need(Boolean.TRUE.equals(en) || Boolean.FALSE.equals(en), "mods." + k, "enabled is not true/false");
            for (String f : List.of("why", "version"))
                need(!m.containsKey(f) || m.get(f) instanceof String, "mods." + k, f + " is not text");
        }
        Map<String, Object> vs = Json.map(b.get("versions"));
        need(vs != null && !vs.isEmpty(), "versions", "empty");
        for (Map.Entry<String, Object> ve : vs.entrySet()) {
            String mc = ve.getKey(), w = "versions." + mc;
            Map<String, Object> v = Json.map(ve.getValue());
            need(Invite.MC_RE.matcher(mc).matches() && v != null, w, "bad entry");
            need(full(Pattern.compile("[0-9]+(\\.[0-9]+){2,3}(-beta)?"), v.get("neoforge")), w, "no NeoForge version");
            Map<String, Object> vm = Json.map(v.get("mods"));
            need(vm != null, w, "no mods");
            for (Map.Entry<String, Object> me : mods.entrySet()) {
                if (enabled(Json.map(me.getValue()))) need(vm.containsKey(me.getKey()), w, "no pin for " + me.getKey());
                else need(!vm.containsKey(me.getKey()), w, me.getKey() + " is a disabled slot but has a pin");
            }
            for (Map.Entry<String, Object> pe : vm.entrySet()) {
                String pw = w + ".mods." + pe.getKey();
                Map<String, Object> p = Json.map(pe.getValue());
                need(mods.containsKey(pe.getKey()) && p != null, pw, "not a mod of this bundle");
                Map<String, Object> mod = Json.map(mods.get(pe.getKey()));
                boolean github = mod.containsKey("github");
                for (String f : github ? List.of("tag", "version_number", "filename", "url", "sha512")
                        : List.of("version_id", "version_number", "filename", "url", "sha512"))
                    need(p.get(f) instanceof String && !((String) p.get(f)).isEmpty(), pw, "no " + f);
                need(positiveInt(p.get("size")), pw, "no size");
                need(full(SHA512, p.get("sha512")), pw, "sha512 is not 128 hex digits");
                need(full(JAR_NAME, p.get("filename")), pw, "filename is not a jar name");
                if (github) {
                    checkGithubModPin(p, pw, (String) mod.get("github"), b, pe.getKey(), mc);
                } else {
                    need(CHANNELS.contains(p.get("channel")), pw, "channel is not release or beta");
                    need(full(MODRINTH_URL, p.get("url")), pw, "url is not on cdn.modrinth.com");
                }
            }
            Object mdo = v.get("moddy");
            if (mdo != null) {
                Map<String, Object> md = Json.map(mdo);
                need(md != null && md.keySet().equals(Set.copyOf(SLOTS)), w + ".moddy", "want release, prerelease and unknown");
                for (String kind : SLOTS)
                    if (md.get(kind) != null) {
                        checkGithubPin(md.get(kind), w + ".moddy." + kind, (String) repos.get("moddy"));
                        checkModJar(md.get(kind), w + ".moddy." + kind, Configs.MODDY_ID);
                    }
            }
            Object wdo = v.get("worlds");
            if (wdo != null) {
                Map<String, Object> wd = Json.map(wdo);
                need(wd != null && Invite.WORLDS.containsAll(wd.keySet()), w + ".worlds", "unknown world");
                for (Map.Entry<String, Object> we : wd.entrySet()) {
                    Map<String, Object> e = Json.map(we.getValue());
                    need(e != null && e.keySet().equals(Set.copyOf(SLOTS)), w + ".worlds." + we.getKey(), "bad entry");
                    for (String kind : SLOTS)
                        if (e.get(kind) != null) {
                            checkGithubPin(e.get(kind), w + ".worlds." + we.getKey() + "." + kind, (String) repos.get("worlds"));
                            checkModJar(e.get(kind), w + ".worlds." + we.getKey() + "." + kind, "moddy" + we.getKey());
                        }
                }
            }
        }
        if (b.containsKey("interim"))
            need(full(INTERIM, b.get("interim")), "interim", "the reason is not a short plain sentence");
        Object uno = b.get("unsupported");
        if (uno != null) {
            Map<String, Object> un = Json.map(uno);
            need(un != null, "unsupported", "not an object");
            for (Map.Entry<String, Object> e : un.entrySet()) {
                need(Invite.MC_RE.matcher(e.getKey()).matches() && !vs.containsKey(e.getKey()), "unsupported." + e.getKey(),
                        "not a Minecraft version, or one the bundle supports");
                need(full(REASON, e.getValue()), "unsupported." + e.getKey(), "the reason is not a short plain sentence");
            }
        }
        Object boo = b.get("beta_only");
        if (boo != null) {
            List<Object> bo = Json.list(boo);
            need(bo != null, "beta_only", "not a list");
            Map<String, Object> so = Json.mapOrEmpty(b, "solo");
            List<String> mcs = new ArrayList<>();
            for (Object m : bo) {
                need(m instanceof String && Invite.MC_RE.matcher((String) m).matches(), "beta_only",
                        Json.repr(String.valueOf(m)) + " is not a Minecraft version");
                need(!vs.containsKey(m) && !so.containsKey(m), "beta_only",
                        m + " is offered (versions or solo), and a beta-only version never is");
                mcs.add((String) m);
            }
            need(mcs.equals(Invite.sortedMc(new java.util.HashSet<>(mcs))), "beta_only", "not sorted oldest first, or a version twice");
        }
        if (b.containsKey("solo")) checkSolo(b);
        if (b.containsKey("summary"))
            need(summarize(b).equals(b.get("summary")), "summary", "does not match the bundle (regenerate it with summarize())");
        return b;
    }

    static final Set<String> SOLO_KEYS = Set.of("neoforge", "neoforge_from", "moddy");

    /** Just Moddy (#22): {@code solo} records NeoForge and Moddy's full release per version, apart from Play with friends. */
    private static void checkSolo(Map<String, Object> b) {
        Map<String, Object> so = Json.map(b.get("solo")), vs = Json.map(b.get("versions"));
        need(so != null, "solo", "not an object");
        String repo = (String) Json.map(b.get("repositories")).get("moddy");
        for (Map.Entry<String, Object> se : so.entrySet()) {
            String mc = se.getKey(), w = "solo." + mc;
            Map<String, Object> e = Json.map(se.getValue());
            need(Invite.MC_RE.matcher(mc).matches() && e != null && e.keySet().equals(SOLO_KEYS), w,
                    "want neoforge, neoforge_from and moddy");
            need(full(Pattern.compile("[0-9]+(\\.[0-9]+){2,3}(-beta)?"), e.get("neoforge")), w, "no NeoForge version");
            need(e.get("neoforge_from") instanceof String && !((String) e.get("neoforge_from")).isEmpty(), w, "no neoforge_from");
            need(e.get("moddy") != null, w, "no Moddy release (Just Moddy needs one)");
            checkGithubPin(e.get("moddy"), w + ".moddy", repo);
            Map<String, Object> md = Json.map(e.get("moddy"));
            need(md.get("asset").equals("moddingfromamod-" + md.get("version") + "+mc" + mc + ".jar"), w + ".moddy",
                    "asset is not Moddy's jar for Minecraft " + mc);
            if (vs.containsKey(mc)) {
                Map<String, Object> v = Json.map(vs.get(mc));
                need(e.get("neoforge").equals(v.get("neoforge")), w, "NeoForge is not versions." + mc + "'s");
                need(e.get("moddy").equals(Json.mapOrEmpty(v, "moddy").get("release")), w,
                        "moddy is not versions." + mc + ".moddy.release");
            }
        }
        for (Map.Entry<String, Object> ve : vs.entrySet())
            if (Json.truthy(Json.mapOrEmpty(Json.map(ve.getValue()), "moddy").get("release")))
                need(so.containsKey(ve.getKey()), "solo", "no entry for " + ve.getKey() + ", which pins a full Moddy release");
    }

    /**
     * Every Minecraft version Just Moddy is offered on, oldest first: {mc: {neoforge, neoforge_from, moddy}}, from the
     * bundle's {@code solo}, or for a bundle without one, the versions of {@code versions} with a full Moddy release.
     */
    public static Map<String, Map<String, Object>> soloVersions(Map<String, Object> b) {
        Map<String, Object> so = Json.map(b.get("solo"));
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (so == null) {
            Map<String, Object> vs = Json.map(b.get("versions"));
            for (String mc : Invite.sortedMc(vs.keySet())) {
                Map<String, Object> v = Json.map(vs.get(mc));
                Object rel = Json.mapOrEmpty(v, "moddy").get("release");
                if (!Json.truthy(rel)) continue;
                Object from = v.get("neoforge_from");
                out.put(mc, Json.obj("neoforge", v.get("neoforge"), "neoforge_from", Json.truthy(from) ? from : "",
                        "moddy", rel));
            }
            return out;
        }
        for (String mc : Invite.sortedMc(so.keySet())) out.put(mc, Json.map(so.get(mc)));
        return out;
    }

    public static boolean soloSupports(Map<String, Object> b, String mc) {
        return mc != null && soloVersions(b).containsKey(mc);
    }

    public static boolean friendsSupports(Map<String, Object> b, String mc) {
        return supports(b, mc);
    }

    /** The version Just Moddy offers first: the newest that also has Play with friends, else the newest (or null). */
    public static String soloDefault(Map<String, Object> b) {
        String any = null, both = null;
        for (String mc : soloVersions(b).keySet()) {
            any = mc;
            if (friendsSupports(b, mc)) both = mc;
        }
        return both != null ? both : any;
    }

    /** A bundle written for a newer installer (F27): the player downloads the newest one (bundle.py has the same words). */
    public static String newerSchemaLine(Object schema) {
        return "this needs a newer installer (bundle schema " + schema + ", this installer reads " + SCHEMA
                + "): download the newest Moddy Friends installer from " + INSTALLER_PAGE + " and run it again";
    }

    static String pyRepr(Object o) {
        if (o == null) return "None";
        if (o instanceof String) return Json.repr((String) o);
        if (o instanceof Boolean) return (Boolean) o ? "True" : "False";
        return String.valueOf(o);
    }

    static boolean enabled(Map<String, Object> m) {
        return Json.truthy(m.getOrDefault("enabled", true));
    }

    /**
     * The Minecraft versions NeoForge only ever had a beta (test) release for (F24): never offered anywhere, and a game
     * on one is shown greyed with {@link #betaOnlyLine}. An older bundle has no {@code beta_only} (none).
     */
    public static List<String> betaOnly(Map<String, Object> b) {
        List<String> out = new ArrayList<>();
        List<Object> l = b == null ? null : Json.list(b.get("beta_only"));
        if (l != null) for (Object o : l) out.add((String) o);
        return out;
    }

    public static boolean isBetaOnly(Map<String, Object> b, String mc) {
        return mc != null && betaOnly(b).contains(mc);
    }

    /** The one line a player sees for a game on a beta-only version (moddy_friends/bundle.py has the same words). */
    public static String betaOnlyLine(String mc) {
        return "Minecraft " + mc + " only ever had a test version of NeoForge, so Moddy can't be added to it.";
    }

    /** The website's (and the README's) view of a bundle; a beta-only version is left out altogether (F24). */
    public static Map<String, Object> summarize(Map<String, Object> b) {
        Map<String, Object> vs = Json.map(b.get("versions"));
        Map<String, Object> un = Json.mapOrEmpty(b, "unsupported");
        Map<String, Object> groups = new LinkedHashMap<>();
        List<String> beta = betaOnly(b);
        for (String mc : Invite.sortedMc(un.keySet())) {
            if (beta.contains(mc)) continue;
            @SuppressWarnings("unchecked")
            List<Object> l = (List<Object>) groups.computeIfAbsent((String) un.get(mc), k -> new ArrayList<>());
            l.add(mc);
        }
        List<Object> without = new ArrayList<>();
        for (String mc : Invite.sortedMc(vs.keySet())) {
            Map<String, Object> md = Json.mapOrEmpty(Json.map(vs.get(mc)), "moddy");
            if (!Json.truthy(md.get("release"))) without.add(mc);
        }
        return Json.obj("supported", String.join(", ", Invite.sortedMc(vs.keySet())), "unsupported", groups,
                "without_moddy", without);
    }

    /** The one serialisation: sorted keys, two-space indent, ASCII, a final newline. */
    public static String dumps(Map<String, Object> b) {
        return Json.pretty(b) + "\n";
    }

    public static Map<String, Object> parse(String text, String wantId) {
        Object o;
        try {
            o = Json.parse(text);
        } catch (Json.JsonError e) {
            throw new Refuse.BadBundle("bundle: not JSON");
        }
        Map<String, Object> b = validate(o);
        if (wantId != null && !wantId.equals(b.get("id")))
            throw new Refuse.BadBundle("bundle: asked for " + wantId + ", the file is " + b.get("id"));
        return b;
    }

    // ── where bundles come from ───────────────────────────────────────────────────────────────────────────────────

    /**
     * A folder of bundles: the repository's bundles/, a test's, or {@code --bundle-dir}. The shipped installer never
     * chooses from one (F27): it reads {@link #current} and fetches a named bundle with {@link #fetch}.
     */
    public interface Store {
        List<String> ids();

        /** The file's text, or null when this store has no bundle of that id. */
        String read(String id);

        String describe();
    }

    public static Store folder(Path dir) {
        return new Store() {
            public List<String> ids() {
                List<String> out = new ArrayList<>();
                if (Files.isDirectory(dir)) {
                    try (var s = Files.list(dir)) {
                        s.forEach(p -> {
                            String n = p.getFileName().toString();
                            if (n.endsWith(".json")) {
                                String stem = n.substring(0, n.length() - 5);
                                if (Invite.BUNDLE_RE.matcher(stem).matches()) out.add(stem);
                            }
                        });
                    } catch (IOException e) {
                        return out;
                    }
                }
                out.sort(ID_ORDER);
                return out;
            }

            public String read(String id) {
                Path p = dir.resolve(id + ".json");
                try {
                    // universal newlines, as Python's read_text: a checkout with core.autocrlf gives \r\n
                    return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n") : null;
                } catch (IOException e) {
                    throw new Refuse.BadBundle("bundle " + id + ": " + e.getMessage());
                }
            }

            public String describe() {
                return dir.toString();
            }
        };
    }

    public static final Comparator<String> ID_ORDER = Comparator.comparing((String i) -> i.split("\\.")[0])
            .thenComparing(i -> new java.math.BigInteger(i.split("\\.")[1]));

    public static Map<String, Object> newestLocal(Store store) {
        List<String> ids = store.ids();
        if (ids.isEmpty()) throw new Refuse.BadBundle("no bundle in " + store.describe());
        return loadLocal(ids.get(ids.size() - 1), store);
    }

    public static Map<String, Object> loadLocal(String id, Store store) {
        String t = store.read(id);
        return t == null ? null : parse(t, id);
    }

    /** The words for a bundle that could not be downloaded: the installer needs the internet (F27). */
    public static String offlineLine(String what, IOException e) {
        return "Moddy Friends needs the internet: " + what + " could not be downloaded from GitHub (" + e.getMessage()
                + "). Check the connection and try again.";
    }

    /**
     * The bundle to install from now (F27): current.json on this repository's rolling {@code bundles} release, read at
     * run time, so a pin change needs no new installer. There is no built-in fallback: without it, nothing is installed.
     */
    public static Map<String, Object> current(Net net) {
        byte[] raw;
        try {
            raw = net.get(CURRENT_URL, Net.MAX_JSON);
        } catch (IOException e) {
            throw new Refuse.BadBundle(offlineLine("the list of what to install (" + CURRENT_URL + ")", e));
        }
        return parse(new String(raw, StandardCharsets.UTF_8), null);
    }

    /**
     * Bundle {@code id}: from {@code store} when one is given (tests, {@code --bundle-dir}), else bundle-&lt;id&gt;.json on
     * the rolling {@code bundles} release (a plain download), else that asset on any of this repository's releases (the
     * API, paged: the bundles published with an installer release before F27).
     */
    public static Map<String, Object> fetch(String id, Net net, Store store) {
        if (id == null || !Invite.BUNDLE_RE.matcher(id).matches())
            throw new Refuse.BadBundle(pyRepr(id) + " is not a bundle id");
        if (store != null) {
            Map<String, Object> b = loadLocal(id, store);
            if (b != null) return b;
        }
        String name = "bundle-" + id + ".json";
        byte[] direct;
        try {
            direct = net.get(DOWNLOADS + name, Net.MAX_JSON);
        } catch (IOException e) {
            direct = null;                      // not on the rolling release (or no answer): ask the release list
        }
        if (direct != null) return parse(new String(direct, StandardCharsets.UTF_8), id);
        List<Object> rels;
        try {
            rels = net.githubReleases(FRIENDS_REPO);
        } catch (IOException e) {
            throw new Refuse.BadBundle(offlineLine("bundle " + id + " (" + name + ")", e));
        }
        for (Object ro : rels) {
            Map<String, Object> r = Json.map(ro);
            if (r == null || Json.truthy(r.get("draft"))) continue;
            List<Object> assets = Json.list(r.get("assets"));
            for (Object ao : assets == null ? List.of() : assets) {
                Map<String, Object> a = Json.map(ao);
                if (a == null) continue;
                String url = a.get("browser_download_url") instanceof String ? (String) a.get("browser_download_url") : "";
                if (name.equals(a.get("name")) && url.startsWith("https://github.com/" + FRIENDS_REPO + "/releases/download/")) {
                    try {
                        return parse(new String(net.get(url, Net.MAX_JSON), StandardCharsets.UTF_8), id);
                    } catch (IOException e) {
                        throw new Refuse.BadBundle("bundle " + id + ": download failed (" + e.getMessage() + ")");
                    }
                }
            }
        }
        throw new Refuse.BadBundle("bundle " + id + " is not published (no " + name + " in " + FRIENDS_REPO
                + "'s releases): the host may need a newer installer, or the invitation is wrong");
    }

    public static List<String> enabledMods(Map<String, Object> b) {
        Map<String, Object> mods = Json.map(b.get("mods"));
        List<String> out = new ArrayList<>();
        for (String k : new TreeSet<>(mods.keySet())) if (enabled(Json.map(mods.get(k)))) out.add(k);
        return out;
    }

    public static Map<String, Object> version(Map<String, Object> b, String mc) {
        return Json.map(Json.map(b.get("versions")).get(mc));
    }

    public static boolean supports(Map<String, Object> b, String mc) {
        return mc != null && Json.map(b.get("versions")).containsKey(mc);
    }

    public static String supportedLine(Map<String, Object> b) {
        return String.join(", ", Invite.sortedMc(Json.map(b.get("versions")).keySet()));
    }
}
