package moddyfriends;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * host, join, solo, repair and uninstall (moddy_friends/core.py), with the same rules and words.
 *
 * <p>Writes only: jars named by the bundle into an instance's mods/ (a jar of the same mod id moved to mods-replaced/),
 * the state file next to mods/, for a host two settings files ({@link Configs}: e4all's Online Mode, AutoModpack's
 * pack), and -- for a guest, and for Just Moddy ({@code solo}, #22) -- NeoForge, Minecraft's own files, the Launcher's Java and one new launcher profile with its
 * own game folder. The host's other mods and settings reach a friend through AutoModpack when they join (F17), not
 * through this installer. Never launches the game, never handles an account token, never touches a launcher's database.
 */
public final class Core {
    public static final Pattern MODDY_JAR = Pattern.compile("moddingfromamod-([0-9]+\\.[0-9]+\\.[0-9]+)\\+mc([0-9.]+)\\.jar");
    public static final String REMOVED = "mods-removed-moddy-friends";
    public static final String REPLACED = "mods-replaced";
    public static final String AUTOMODPACK_LINE = "%1$s's other mods and settings come from %1$s's game when you first join "
            + "(AutoModpack); they stay in this profile, never in your own games.";
    public static final String FAMILY = "On a player's Microsoft account in a family group, a guardian must allow multiplayer "
            + "once, in Microsoft Family Safety (family.microsoft.com: the player's Xbox settings, \"You can join multiplayer games\").";

    private Core() {}

    /** The seams a test (or the window) fills: where launchers keep instances, the bundles, the NeoForge step. */
    public static final class Context {
        public List<Instances.Root> roots;                 // null: this system's launcher folders
        /** null: the published bundles (F27: current.json, read at run time); a folder for the tests and --bundle-dir. */
        public Bundle.Store bundles = defaultBundles();
        public Game.Plat plat = Game.Plat.host();
        public Game.Runner runner = Game.PROCESS;
        public GameStep game;                              // null: Game.ensureGame
        public boolean checkLauncher = true;               // refuse while the Minecraft Launcher runs
        public Path cache = defaultCache();                // null: no download cache

        public interface GameStep {
            String ensure(Net net, Game.Plat plat, Path mcdir, String mc, String neo, boolean dry, Feedback fb) throws IOException;
        }

        String ensureGame(Net net, Path mcdir, String mc, String neo, boolean dry, Feedback fb) throws IOException {
            return game != null ? game.ensure(net, plat, mcdir, mc, neo, dry, fb)
                    : Game.ensureGame(net, plat, mcdir, mc, neo, dry, fb, runner);
        }
    }

    /**
     * The test seam behind {@link Context#bundles}: the system property {@code moddyfriends.bundleDir} (the desktop
     * drive sets it, so CI's window walk reads the repository's bundles), else null: the published ones.
     */
    static Bundle.Store defaultBundles() {
        String dir = System.getProperty("moddyfriends.bundleDir");
        return dir == null || dir.isEmpty() ? null : Bundle.folder(Path.of(dir));
    }

    /** The command line's options. */
    public static final class Args {
        public String cmd, instance, minecraftDir, name, worlds, bundle, code, decode, action, who, friendsFile, mc;
        public boolean yes, dryRun, noModdy, newGame;
    }

    /**
     * One line per mod the bundle pins as a pre-release for {@code mc}: only an interim bundle may (F21), and the
     * player is told so.
     */
    public static List<String> interimLines(Map<String, Object> b, String mc) {
        List<String> out = new ArrayList<>();
        Map<String, Object> vm = Json.map(Bundle.version(b, mc).get("mods"));
        for (String k : Bundle.enabledMods(b)) {
            Map<String, Object> pin = Json.map(vm.get(k));
            if (Boolean.TRUE.equals(pin.get("prerelease")))
                out.add("NOTE: " + Json.map(Json.map(b.get("mods")).get(k)).get("name") + " " + pin.get("version_number")
                        + " is a pre-release: bundle " + b.get("id") + " is an interim one (" + b.get("interim") + ").");
        }
        return out;
    }

    public static String noModdyLine(String mc) {
        return "Moddy is not available for Minecraft " + mc + " yet (no release for that version): friend play works "
                + "without it, everyone just plays without the wish watch.";
    }

    // ── the files of a set ────────────────────────────────────────────────────────────────────────────────────────

    /** One file to install: where from, which hash, and (from a state file) whether this installer owns it. */
    public static final class Spec {
        public final String key, name, url, algo, hash;
        public final Long size;
        public final Boolean ours;

        Spec(String key, String name, String url, Long size, String algo, String hash, Boolean ours) {
            this.key = key;
            this.name = name;
            this.url = url;
            this.size = size;
            this.algo = algo;
            this.hash = hash;
            this.ours = ours;
        }
    }

    public static List<Spec> fileSpecs(Map<String, Object> b, String mc, String moddy, List<String> worlds) {
        Map<String, Object> v = Bundle.version(b, mc);
        List<Spec> out = new ArrayList<>();
        for (String k : Bundle.enabledMods(b)) {
            Map<String, Object> p = Json.map(Json.map(v.get("mods")).get(k));
            out.add(new Spec(k, (String) p.get("filename"), (String) p.get("url"), (Long) p.get("size"), "sha512",
                    (String) p.get("sha512"), null));
        }
        if (moddy != null) {
            Map<String, Object> p = Invite.moddyRelease(b, mc, moddy);
            out.add(new Spec("moddy", (String) p.get("asset"), (String) p.get("url"), (Long) p.get("size"), "sha256",
                    (String) p.get("sha256"), null));
            for (String w : worlds) {
                Map<String, Object> q = Invite.worldRelease(b, mc, w);
                out.add(new Spec("worlds-" + w, (String) q.get("asset"), (String) q.get("url"), (Long) q.get("size"), "sha256",
                        (String) q.get("sha256"), null));
            }
        }
        return out;
    }

    static List<Spec> specsFromState(Map<String, Object> st) {
        List<Spec> out = new ArrayList<>();
        for (Object fo : Json.list(st.get("files"))) {
            Map<String, Object> f = Json.map(fo);
            String algo = Json.truthy(f.get("sha512")) ? "sha512" : "sha256";
            Object ours = f.getOrDefault("ours", true);
            out.add(new Spec(Json.str(f.get("key")), (String) f.get("name"), (String) f.get("url"), Json.integer(f.get("size")),
                    algo, (String) f.get(algo), Json.truthy(ours)));
        }
        return out;
    }

    /**
     * The file's bytes, checked against its pinned hash before anything is written: from the download cache when it
     * holds them (checked again), else downloaded and then cached. The cache is content-addressed
     * ({@code <algo>-<hash>}), so a file can only ever be found under the hash it has.
     */
    static byte[] fetchChecked(Net net, Spec s, Feedback fb, Path cache) throws IOException {
        Path hit = cache == null ? null : cache.resolve(s.algo + "-" + s.hash);
        if (hit != null && Files2.fileHas(hit, s.algo, s.hash)) {
            fb.log("  " + s.name + ": from the download cache");
            return Files.readAllBytes(hit);
        }
        fb.log("  downloading " + s.name);
        byte[] data = net.get(s.url, Net.MAX_FILE, n -> fb.progress(s.name, n, s.size == null ? 0 : s.size));
        if (!Files2.hash(data, s.algo).equals(s.hash))
            throw new Refuse(s.name + ": its " + s.algo + " does not match the bundle's pin -- nothing was written");
        if (hit != null) {
            try {
                Files.createDirectories(cache);
                Files2.writeAtomic(hit, data);
            } catch (IOException e) {
                fb.log("  (the download cache could not be written: " + e.getMessage() + ")");
            }
        }
        return data;
    }

    /** Where downloads are kept between runs: MODDY_FRIENDS_CACHE, else this system's cache folder. */
    public static Path defaultCache() {
        String e = System.getenv("MODDY_FRIENDS_CACHE");
        if (e != null && !e.isEmpty()) return Path.of(e);
        Path h = Path.of(System.getProperty("user.home"));
        if (Files2.isWindows()) {
            String l = System.getenv("LOCALAPPDATA");
            return (l != null && !l.isEmpty() ? Path.of(l) : h.resolve("AppData/Local")).resolve("moddy-friends/cache");
        }
        if (Files2.isMac()) return h.resolve("Library/Caches/moddy-friends");
        String x = System.getenv("XDG_CACHE_HOME");
        return (x != null && !x.isEmpty() ? Path.of(x) : h.resolve(".cache")).resolve("moddy-friends");
    }

    /** -> (the state file's files, the jars moved to mods-replaced/). */
    public static final class Installed {
        public final List<Object> files;
        public final List<Map<String, Object>> replaced;

        Installed(List<Object> files, List<Map<String, Object>> replaced) {
            this.files = files;
            this.replaced = replaced;
        }
    }

    static Set<String> wasOurs(Map<String, Object> prev) {
        Set<String> s = new HashSet<>();
        List<Object> files = prev == null ? null : Json.list(prev.get("files"));
        for (Object fo : files == null ? List.of() : files) {
            Map<String, Object> f = Json.map(fo);
            if (Json.truthy(f.getOrDefault("ours", true))) s.add((String) f.get("name"));
        }
        return s;
    }

    /** Every jar of {@code specs} into &lt;gameDir&gt;/mods: all downloaded and checked first, then placed. */
    public static Installed installFiles(Path gameDir, List<Spec> specs, Net net, Feedback fb, Map<String, Object> prev,
                                         Path cache) throws IOException {
        Path mods = gameDir.resolve("mods");
        Set<String> was = wasOurs(prev);
        Map<String, byte[]> data = new HashMap<>();
        List<Game.Jar> jars = new ArrayList<>();
        List<Object> files = new ArrayList<>();
        for (Spec s : specs) {
            fb.checkCancel();
            Path dest = mods.resolve(s.name);
            boolean present = Files2.fileHas(dest, s.algo, s.hash);
            byte[] blob = present ? Files.readAllBytes(dest) : fetchChecked(net, s, fb, cache);
            String sha256 = Files2.hash(blob, "sha256");
            List<String> modids;
            try {
                modids = new ArrayList<>(new java.util.TreeSet<>(Files2.jarModids(blob)));
            } catch (IOException | RuntimeException e) {
                throw new Refuse(s.name + ": not a readable mod jar -- nothing was written");
            }
            data.put(s.name, blob);
            fb.fileDone(s.name);
            jars.add(new Game.Jar(s.name, sha256, modids));
            boolean ours = s.ours != null ? s.ours : (!present || was.contains(s.name));
            Map<String, Object> e = Json.obj("key", s.key, "name", s.name, "path", "mods/" + s.name, "url", s.url,
                    "size", (long) blob.length, "sha256", sha256, "ours", ours);
            if (s.algo.equals("sha512")) e.put("sha512", s.hash);
            files.add(e);
        }
        List<Map<String, Object>> replaced = new ArrayList<>();
        for (Map<String, Object> r : replacedBy(mods, jars)) if (!was.contains(r.get("name"))) replaced.add(r);
        fb.checkCancel();
        Game.place(mods, jars, data, fb);
        return new Installed(files, replaced);
    }

    /** The jars in {@code modsDir} that place() will move to mods-replaced/ for {@code jars}. */
    static List<Map<String, Object>> replacedBy(Path modsDir, List<Game.Jar> jars) throws IOException {
        Set<String> want = new HashSet<>(), names = new HashSet<>();
        for (Game.Jar j : jars) {
            want.addAll(j.modids);
            names.add(j.name);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Path p : Files2.jars(modsDir)) {
            if (names.contains(p.getFileName().toString())) continue;
            List<String> ids;
            try {
                ids = new ArrayList<>(new java.util.TreeSet<>(Files2.jarModids(p)));
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (ids.stream().anyMatch(want::contains))
                out.add(Json.obj("name", p.getFileName().toString(), "sha256", Files2.hashFile(p, "sha256"),
                        "modids", new ArrayList<Object>(ids)));
        }
        return out;
    }

    /** Every jar this installer has moved aside in this instance, across runs (the newest record of a name wins). */
    static List<Object> mergeReplaced(Map<String, Object> prev, List<Map<String, Object>> fresh) {
        Map<String, Object> by = new TreeMap<>();
        List<Object> old = prev == null ? null : Json.list(prev.get("replaced"));
        for (Object r : old == null ? List.of() : old) by.put((String) Json.map(r).get("name"), r);
        for (Map<String, Object> r : fresh) by.put((String) r.get("name"), r);
        return new ArrayList<>(by.values());
    }

    // ── host ──────────────────────────────────────────────────────────────────────────────────────────────────────

    /** The current bundle, or null when it cannot be read (repair works without one). */
    static Map<String, Object> newestBundleOrNull(Net net, Context ctx) {
        try {
            return loadBundle(net, null, ctx.bundles);
        } catch (Refuse e) {
            return null;
        }
    }

    /**
     * Bundle {@code bid} ({@link Bundle#fetch}); with no id, the one to install from now: the newest in {@code store}
     * when there is one (tests, --bundle-dir), else the published current.json (F27; no built-in fallback).
     */
    public static Map<String, Object> loadBundle(Net net, String bid, Bundle.Store store) {
        if (bid != null) return Bundle.fetch(bid, net, store);
        return store != null ? Bundle.newestLocal(store) : Bundle.current(net);
    }

    static Refuse unsupportedRefusal(Map<String, Object> b, String name, String mc) {
        if (Bundle.isBetaOnly(b, mc)) return new Refuse(Bundle.betaOnlyLine(mc));
        String tail = Bundle.soloSupports(b, mc)
                ? " Just Moddy works on Minecraft " + mc + ": solo --mc " + mc + " gives it its own launcher profile." : "";
        return new Refuse(name + " is Minecraft " + mc + ", which is not supported: " + Invite.whyUnsupported(b, mc)
                + ". This installer supports " + Bundle.supportedLine(b) + " (bundle " + b.get("id")
                + "). Make a NeoForge instance of one of those, or host with no --instance for a new game made for you." + tail);
    }

    public static final String SOLO_KEPT = "your Just Moddy profile: it stays as it is (Play with friends goes into another game)";

    /**
     * An instance as the picker shows it; an unsupported one says why it is not offered (a version Just Moddy covers
     * says "Just Moddy only"), and so does Just Moddy's own profile.
     */
    public static String describe(Map<String, Object> b, Instances.Instance i) {
        String d = i.describe();
        if (isSolo(i.gameDir)) return d + " -- " + SOLO_KEPT;
        if (Bundle.supports(b, i.mc)) return d;
        if (Bundle.isBetaOnly(b, i.mc)) return d + " -- " + Bundle.betaOnlyLine(i.mc);
        if (Bundle.soloSupports(b, i.mc)) return d + " -- Just Moddy only: " + Invite.whyUnsupported(b, i.mc);
        return d + " -- not supported: " + Invite.whyUnsupported(b, i.mc);
    }

    /**
     * Why a game cannot be picked, in one short plain line for a parent (F24): a beta-only version says so; any other
     * version Play with friends does not cover yet says it is not ready for it.
     */
    public static String notOfferedLine(Map<String, Object> b, String mc) {
        if (Bundle.isBetaOnly(b, mc)) return Bundle.betaOnlyLine(mc);
        if (mc != null && Invite.MC_RE.matcher(mc).matches() && Invite.compareMc(mc, Invite.FLOOR) < 0)
            return "Minecraft " + mc + " is older than Moddy supports.";
        return "Play with friends isn't ready for Minecraft " + mc + " yet.";
    }

    /**
     * Whether an install this installer made may be repaired: null if so, else the one line saying why not (a game on a
     * beta-only version, F24). Removing it is always allowed.
     */
    public static String unrepairable(Map<String, Object> b, Map<String, Object> st) {
        Object mc = st == null ? null : st.get("mc");
        return mc instanceof String && Bundle.isBetaOnly(b, (String) mc) ? Bundle.betaOnlyLine((String) mc) : null;
    }

    /** True when this installer made {@code gameDir} as a Just Moddy install (its state file says role "solo"). */
    public static boolean isSolo(Path gameDir) {
        try {
            Map<String, Object> st = State.read(gameDir);
            return st != null && "solo".equals(st.get("role"));
        } catch (Refuse.BadState e) {
            return false;
        }
    }

    /** Whether host may offer this instance: a supported version, and not the Just Moddy profile. */
    public static boolean hostable(Map<String, Object> b, Instances.Instance i) {
        return (b == null || Bundle.supports(b, i.mc)) && !isSolo(i.gameDir);
    }

    /**
     * The game host installs into; null: a new game made for the host ({@link #hostTarget}), which is what host picks
     * when this computer has no NeoForge game it can host from, or with {@code --new-game}.
     */
    static Instances.Instance pickInstance(Args a, Ask ask, Feedback fb, Context ctx, Map<String, Object> b) {
        Path mcdir = a.minecraftDir == null ? null : Files2.expand(a.minecraftDir);
        if (a.instance != null) {
            if (a.newGame) throw new Refuse("--instance and --new-game: choose one");
            if (a.mc != null) throw new Refuse("--mc goes with a new game (--new-game); your instance's own version is used");
            Instances.Instance i = Instances.identify(Files2.expand(a.instance), mcdir, ctx.roots);
            if (i == null)
                throw new Refuse("--instance " + a.instance + ": not a NeoForge instance this installer can read (it reads the "
                        + "official launcher's profiles, Prism/MultiMC, the Modrinth App and CurseForge)");
            if (isSolo(i.gameDir)) throw new Refuse(i.name + " is " + SOLO_KEPT + ". Choose another NeoForge game to host from.");
            if (b != null && !Bundle.supports(b, i.mc)) throw unsupportedRefusal(b, i.name, i.mc);
            return i;
        }
        if (a.newGame) return null;
        List<Instances.Instance> found = Instances.discover(mcdir, ctx.roots);
        List<Instances.Instance> ok = new ArrayList<>();
        for (Instances.Instance i : found) if (hostable(b, i)) ok.add(i);
        List<Instances.Instance> skipped = new ArrayList<>();
        for (Instances.Instance i : found) if (!hostable(b, i)) skipped.add(i);
        if (!skipped.isEmpty()) {
            fb.log("Not offered (its Minecraft version is not supported, or it is your Just Moddy profile):");
            for (Instances.Instance i : skipped) fb.log("  - " + describe(b, i));
        }
        if (ok.isEmpty()) {
            fb.log(found.isEmpty() ? "No NeoForge game on this computer yet: " + NEW_GAME_LINE
                    : "No NeoForge game here that Play with friends supports: " + NEW_GAME_LINE);
            return null;
        }
        if (ask.yes) {
            if (ok.size() == 1) {
                fb.log("Using " + ok.get(0).describe());
                return ok.get(0);
            }
            StringBuilder s = new StringBuilder("several NeoForge instances found; name one with --instance (or --new-game):");
            for (Instances.Instance i : found) s.append("\n  ").append(b != null ? describe(b, i) : i.describe());
            throw new Refuse(s.toString());
        }
        List<Instances.Instance> opts = new ArrayList<>(ok);
        List<String> labels = new ArrayList<>();
        for (Instances.Instance i : ok) labels.add(i.describe());
        boolean made = false;
        for (Instances.Instance i : ok) made |= isHostGame(i.gameDir);
        if (!made) {
            opts.add(null);
            labels.add(NEW_GAME_LABEL);
        }
        return ask.choose("Which game should your friends join?", opts, labels, 0);
    }

    public static final String HOST_NAME = "Play with friends";
    public static final String NEW_GAME_LABEL = "A new game made for you (NeoForge, the friends mods and Moddy, in a new "
            + "launcher profile \"" + HOST_NAME + "\")";
    public static final String NEW_GAME_LINE = "this makes a new one for you (NeoForge, the friends mods and Moddy), in a new "
            + "launcher profile \"" + HOST_NAME + "\" with its own game folder.";

    /** Where a host's new game goes: a launcher profile "Play with friends" with its own game folder. */
    public static Target hostTarget(Path mcdir, String mc) {
        String pid = "moddy-host-" + mc;
        return new Target(pid, HOST_NAME, mcdir.resolve("instances").resolve(pid));
    }

    /** True when this installer made {@code gameDir} as a host's new game (its state says role "host" and new_game). */
    public static boolean isHostGame(Path gameDir) {
        try {
            Map<String, Object> st = State.read(gameDir);
            return st != null && "host".equals(st.get("role")) && Boolean.TRUE.equals(st.get("new_game"));
        } catch (Refuse.BadState e) {
            return false;
        }
    }

    /** The Minecraft version of a host's new game: --mc, else the newest Play with friends supports. */
    static String hostGameMc(Args a, Map<String, Object> b) {
        if (a.mc != null) {
            if (!Bundle.supports(b, a.mc)) throw unsupportedRefusal(b, "a new game", a.mc);
            return a.mc;
        }
        List<String> vs = Invite.sortedMc(Json.map(b.get("versions")).keySet());
        if (vs.isEmpty()) throw new Refuse("bundle " + b.get("id") + " supports no Minecraft version for Play with friends");
        return vs.get(vs.size() - 1);
    }

    /**
     * The host's plan for a new game: its folder checked (empty, or a new game this installer made), then the same
     * checks as for a game the host already has.
     */
    public static HostPlan planHostNew(Map<String, Object> b, String mc, Path mcdir, boolean wantModdy, List<String> worlds,
                                       Feedback fb) {
        if (!Bundle.supports(b, mc)) throw unsupportedRefusal(b, "a new game", mc);
        Target t = hostTarget(mcdir, mc);
        Path d = t.dir;
        Map<String, Object> prev = State.read(d);
        if (prev == null && Files.isDirectory(d) && !Files2.children(d).isEmpty())
            throw new Refuse(d + " exists and was not made by this installer -- refusing to touch it");
        if (prev != null && !("host".equals(prev.get("role")) && Boolean.TRUE.equals(prev.get("new_game"))))
            throw new Refuse(d + " belongs to another install -- refusing to touch it");
        String neo = (String) Bundle.version(b, mc).get("neoforge");
        HostPlan p = planHost(b, new Instances.Instance("Minecraft Launcher", t.name, d, mc, neo, t.profile), wantModdy,
                worlds, fb);
        p.newGame = t;
        p.mcdir = mcdir;
        return p;
    }

    static boolean anySlot(Map<String, Object> m) {
        for (String k : Bundle.SLOTS) if (Json.truthy(m.get(k))) return true;
        return false;
    }

    /** -> the Moddy version for the invitation, or null: a pinned Moddy already installed, else the newest full release. */
    public static String hostModdy(Map<String, Object> b, String mc, Path modsDir, boolean want, Feedback fb) {
        if (!want) {
            for (Path p : Files2.children(modsDir))
                if (p.getFileName().toString().startsWith(Configs.MODDY_ID + "-") && p.getFileName().toString().endsWith(".jar")) {
                    fb.log("NOTE: your mods folder has Moddy (" + p.getFileName() + "), but this invitation leaves it out: your "
                            + "friends' pack does not carry Moddy either (each friend installs their own), so a friend without it "
                            + "cannot join. Host without --no-moddy, or take Moddy out of your mods folder.");
                    break;
                }
            return null;
        }
        Map<String, Object> m = Json.map(Bundle.version(b, mc).get("moddy"));
        if (m == null || !anySlot(m)) {
            fb.log("NOTE: " + noModdyLine(mc));
            return null;
        }
        for (Path p : Files2.children(modsDir)) {
            String n = p.getFileName().toString();
            if (!n.startsWith("moddingfromamod-") || !n.endsWith(".jar")) continue;
            Matcher hit = MODDY_JAR.matcher(n);
            Map<String, Object> r = hit.matches() && hit.group(2).equals(mc) ? Invite.moddyRelease(b, mc, hit.group(1)) : null;
            if (r != null && n.equals(r.get("asset")) && Files2.fileHas(p, "sha256", (String) r.get("sha256")))
                return (String) r.get("version");
        }
        if (!Json.truthy(m.get("release"))) {
            Map<String, Object> other = Json.truthy(m.get("unknown")) ? Json.map(m.get("unknown")) : Json.map(m.get("prerelease"));
            String why = Json.truthy(m.get("unknown")) ? "whether it is a full release could not be checked when the bundle was pinned"
                    : "it is a pre-release";
            fb.log("NOTE: the bundle's Moddy for Minecraft " + mc + " is " + other.get("version") + ", and " + why
                    + "; this installer installs full releases: no Moddy this time.");
            return null;
        }
        return (String) Json.map(m.get("release")).get("version");
    }

    /** The host's Java name, checked with Mojang: {"name" (as Mojang spells it), "uuid"}. */
    public static Map<String, Object> hostName(Net net, String name, Ask ask) {
        if (name == null || name.isEmpty()) {
            if (ask.yes) throw new Refuse("--yes needs --name: your Minecraft Java Edition name");
            name = Invite.pyStrip(ask.read("Your Minecraft Java Edition name: "));
        }
        return javaAccount(net, name, "your");
    }

    /**
     * {"name" (as Mojang spells it), "uuid"} of the Java account {@code name}, checked with Mojang; {@code whose}
     * ("your", "their") is whose in-game name the refusal says it is.
     */
    public static Map<String, Object> javaAccount(Net net, String name, String whose) {
        if (name == null || !Invite.NAME_RE.matcher(name).matches())
            throw new Refuse(Json.repr(name) + " is not a Java Edition name (3-16 letters, digits or _)");
        Map<String, Object> prof;
        try {
            prof = net.mojangProfile(name);
        } catch (IOException e) {
            throw new Refuse("Mojang's name lookup could not be reached (" + e.getMessage()
                    + "); check your connection and run this again");
        }
        if (prof == null)
            throw new Refuse("there is no Java Edition account named " + Json.repr(name) + ": check the spelling (it is "
                    + whose + " in-game name)");
        String uid = String.valueOf(prof.getOrDefault("id", "")).toLowerCase(java.util.Locale.ROOT).replace("-", "");
        Object canon = prof.get("name");
        if (!Invite.UUID_RE.matcher(uid).matches() || !(canon instanceof String) || !Invite.NAME_RE.matcher((String) canon).matches())
            throw new Refuse("Mojang's answer for that name was not a Java account");
        return Json.obj("name", canon, "uuid", uid);
    }

    /** The checked worlds of --worlds, in the canonical order. */
    public static List<String> parseWorlds(String s) {
        List<String> got = new ArrayList<>(), bad = new ArrayList<>();
        for (String w : (s == null ? "" : s).split(",")) if (!w.isEmpty()) got.add(w);
        for (String w : got) if (!Invite.WORLDS.contains(w)) bad.add(w);
        if (!bad.isEmpty())
            throw new Refuse("--worlds: unknown " + String.join(", ", bad) + " (there are: " + String.join(", ", Invite.WORLDS) + ")");
        List<String> out = new ArrayList<>();
        for (String w : Invite.WORLDS) if (got.contains(w)) out.add(w);
        return out;
    }

    /** The host's plan: everything decided, nothing written. */
    public static final class HostPlan {
        public Map<String, Object> bundle;
        public Instances.Instance inst;
        public String mc, neoforge, moddy, code;
        public List<String> worlds;
        public Map<String, Object> who;
        public List<Spec> specs;
        public Map<String, Object> prev;
        /** Non-null: a new game made for the host, in {@link #mcdir}'s launcher. */
        public Target newGame;
        public Path mcdir;

        public String link() {
            return Invite.link(code);
        }
    }

    /** The Moddy and Moddy Worlds checks, the name lookup aside (it is done once the rest passes). */
    public static HostPlan planHost(Map<String, Object> b, Instances.Instance inst, boolean wantModdy, List<String> worlds,
                                    Feedback fb) {
        String mc = inst.mc;
        if (!Bundle.supports(b, mc)) throw unsupportedRefusal(b, inst.name, mc);
        Map<String, Object> v = Bundle.version(b, mc);
        HostPlan p = new HostPlan();
        p.bundle = b;
        p.inst = inst;
        p.mc = mc;
        p.neoforge = (String) v.get("neoforge");
        p.prev = State.read(inst.gameDir);
        p.worlds = worlds;
        String moddy = hostModdy(b, mc, inst.gameDir.resolve("mods"), wantModdy, fb);
        if (!worlds.isEmpty() && moddy == null) throw new Refuse("Moddy Worlds need Moddy, and Moddy is not part of this install");
        for (String w : worlds)
            if (Invite.worldRelease(b, mc, w) == null)
                throw new Refuse("bundle " + b.get("id") + " pins no full release of Moddy Worlds " + w + " for Minecraft " + mc
                        + (v.get("worlds") == null ? " (Moddy Worlds were not pinned in this bundle)" : ""));
        for (String w : worlds) {
            Map<String, Object> wr = Invite.worldRelease(b, mc, w);
            String corePin = Json.str(wr.get("requires_core"));
            if (Invite.worldNeedsNewer(b, mc, w, moddy) != null)
                throw new Refuse("Moddy Worlds " + w + " " + wr.get("version") + " needs Moddy " + corePin + " or newer, and "
                        + "this install has Moddy " + moddy + " (bundle " + b.get("id") + "'s newest full release for Minecraft "
                        + mc + "): the game would refuse to start. Host without --worlds for now.");
            if (corePin != null && !corePin.isEmpty() && !corePin.equals(moddy))
                fb.log("NOTE: Moddy Worlds " + w + " " + wr.get("version") + " was built against Moddy " + corePin
                        + "; this install has Moddy " + moddy + ".");
            Map<String, Object> rel = Json.map(Json.mapOrEmpty(Json.mapOrEmpty(v, "worlds"), w).get("release"));
            if (wr != rel)
                fb.log("NOTE: Moddy Worlds " + w + ": whether " + wr.get("version") + " is a full release could not "
                        + "be checked when the bundle was pinned.");
        }
        p.moddy = moddy;
        p.specs = fileSpecs(b, mc, moddy, worlds);
        return p;
    }

    /** The invitation code, once the host's name is known. */
    public static void sign(HostPlan p, Map<String, Object> who) {
        p.who = who;
        p.code = Invite.encode(new Invite.Invitation((String) who.get("name"), (String) who.get("uuid"), p.mc, p.neoforge,
                (String) p.bundle.get("id"), p.moddy, p.worlds));
    }

    /** Writes the host's install (for a new game: NeoForge and its launcher profile first). */
    public static void installHost(HostPlan p, Net net, Feedback fb, Context ctx) throws IOException {
        Path game = p.inst.gameDir;
        String vid = p.newGame != null ? ctx.ensureGame(net, p.mcdir, p.mc, p.neoforge, false, fb) : null;
        Installed got = installFiles(game, p.specs, net, fb, p.prev, ctx.cache);
        moveOut(game, stale(p.prev, got.files), fb);
        fb.checkCancel();
        List<Object> config = Configs.applyHost(game, fb, p.prev);
        if (p.newGame != null) {
            Map<String, Map<String, Object>> entries = new LinkedHashMap<>();
            entries.put(p.newGame.profile, Json.obj("name", p.newGame.name, "type", "custom", "lastVersionId", vid,
                    "gameDir", game.toString(), "icon", "Furnace"));
            List<String> prob = Game.addProfiles(p.mcdir, entries, false, fb, ctx.checkLauncher);
            if (!prob.isEmpty()) throw new Refuse(String.join("; ", prob));
        }
        Map<String, Object> st = Json.obj("role", "host", "bundle", p.bundle.get("id"), "mc", p.mc, "neoforge", p.neoforge,
                "host", p.who, "moddy", p.moddy, "worlds", new ArrayList<Object>(p.worlds), "profile", p.inst.profile,
                "files", got.files, "replaced", mergeReplaced(p.prev, got.replaced), "config", config);
        if (p.newGame != null) st.put("new_game", true);
        State.write(game, st);
    }

    /** What the host does after {@code host}. */
    public static List<String> hostNext(String name) {
        return List.of("Send it to your friends: the page tells them how to install. Next steps for you:",
                "  1. Add each friend to your friends list by their Java name: friends add NAME (or Friends in the window).",
                "  2. Open your launcher, play \"" + name + "\", open a world and choose Open to LAN.",
                "  3. Send your friends the address e4all puts in the chat: they join with it (Multiplayer, Direct Connection).",
                "     When a friend first joins, AutoModpack gives them the rest of your mods and settings.");
    }

    /** What a friend does after {@code join}. */
    public static List<String> guestNext(String profile, String hn) {
        return List.of("Done. Next:",
                "  1. Open the Minecraft Launcher, pick the profile \"" + profile + "\" and press Play (sign in if asked).",
                "  2. Ask " + hn + " to add your Java name to their friends list, and for the address of their game.",
                "  3. Choose Multiplayer, then Direct Connection, and paste the address. The first time, AutoModpack fetches",
                "     " + hn + "'s other mods and settings and restarts the game once.",
                "  " + FAMILY);
    }

    static List<Map<String, Object>> stale(Map<String, Object> prev, List<Object> files) {
        Set<String> now = new HashSet<>();
        for (Object f : files) now.add((String) Json.map(f).get("name"));
        List<Map<String, Object>> out = new ArrayList<>();
        List<Object> old = prev == null ? null : Json.list(prev.get("files"));
        for (Object fo : old == null ? List.of() : old) {
            Map<String, Object> f = Json.map(fo);
            if (Json.truthy(f.getOrDefault("ours", true)) && !now.contains(f.get("name"))) out.add(f);
        }
        return out;
    }

    public static int host(Args a, Net net, Ask ask, Feedback fb, Context ctx) throws IOException {
        Map<String, Object> b = loadBundle(net, a.bundle, ctx.bundles);
        Instances.Instance picked = pickInstance(a, ask, fb, ctx, b);
        List<String> worlds = parseWorlds(a.worlds);
        Path mcdir = a.minecraftDir != null ? Files2.expand(a.minecraftDir) : defaultMcdir();
        HostPlan p = picked != null ? planHost(b, picked, !a.noModdy, worlds, fb)
                : planHostNew(b, hostGameMc(a, b), mcdir, !a.noModdy, worlds, fb);
        Instances.Instance inst = p.inst;
        sign(p, hostName(net, a.name, ask));
        fb.log("");
        if (p.newGame != null)
            fb.log("Plan: a new game, Minecraft " + p.mc + ", NeoForge " + p.neoforge + ", bundle " + b.get("id")
                    + (p.prev != null ? " (already installed: this run repairs it)" : ""));
        else fb.log("Plan: " + inst.name + " (" + inst.launcher + "), Minecraft " + p.mc + ", bundle " + b.get("id"));
        for (Spec s : p.specs) fb.log("  " + s.name);
        fb.log("  into " + inst.gameDir.resolve("mods") + " (other jars stay; an older copy of one of these is moved to mods-replaced/)");
        fb.log("  and the settings " + Configs.E4ALL + " (Online Mode on), " + Configs.AMP + " (what AutoModpack sends your friends) and "
                + Configs.AMP_CLIENT + " (AutoModpack keeps Moddy Friends, Moddy and Moddy Worlds)");
        if (p.newGame != null)
            fb.log("  in a new launcher profile \"" + p.newGame.name + "\", game folder " + p.newGame.dir);
        if (!p.neoforge.equals(inst.neoforge))
            fb.log("  your instance runs NeoForge " + inst.neoforge + "; your friends get " + p.neoforge + " (the bundle's). If the "
                    + "game refuses to start, update NeoForge in your launcher to that version.");
        for (String line : interimLines(b, p.mc)) fb.log(line);
        if (a.dryRun) {
            fb.log("");
            fb.log("Dry run: the invitation link this would produce (do not send it: nothing is installed yet):");
            fb.log("  " + p.link());
            if (p.newGame != null) ctx.ensureGame(net, p.mcdir, p.mc, p.neoforge, true, fb);
            fb.log("--dry-run: nothing was written.");
            return 0;
        }
        if (!ask.confirm("Install it?", true)) throw new Refuse("stopped: nothing was written");
        installHost(p, net, fb, ctx);
        fb.log("");
        fb.log("Done. Your invitation link:");
        fb.log("  " + p.link());
        for (String line : hostNext(inst.name)) fb.log(line);
        if (p.moddy == null && !a.noModdy) fb.log("  (Moddy is not in this invitation; see the note above.)");
        return 0;
    }

    // ── join ──────────────────────────────────────────────────────────────────────────────────────────────────────

    /** Where a guest's install goes: a new launcher profile with its own game folder. */
    public static final class Target {
        public final String profile, name;
        public final Path dir;

        Target(String profile, String name, Path dir) {
            this.profile = profile;
            this.name = name;
            this.dir = dir;
        }
    }

    public static Target guestTarget(Path mcdir, Invite.Invitation inv) {
        String pid = "moddy-friends-" + inv.hostName.toLowerCase(java.util.Locale.ROOT) + "-" + inv.mc;
        return new Target(pid, "Play with " + inv.hostName, mcdir.resolve("instances").resolve(pid));
    }

    public static Path defaultMcdir() {
        String e = System.getenv("MINECRAFT_DIR");
        return e != null && !e.isEmpty() ? Path.of(e) : Instances.officialDefault();
    }

    /** The guest's plan: the invitation checked against its bundle, the target folder checked. */
    public static final class JoinPlan {
        public Invite.Invitation inv;
        public Map<String, Object> bundle;
        public Path mcdir;
        public Target target;
        public Map<String, Object> prev;
        public List<Spec> specs;
    }

    /** The invitation's own checks only (no network): the window's "check it" step uses this first. */
    public static Invite.Invitation checkCode(String code) {
        try {
            return Invite.decode(code);
        } catch (Refuse.BadInvite e) {
            throw new Refuse("invitation refused: " + e.getMessage());
        }
    }

    public static JoinPlan planJoin(String code, Path mcdir, Net net, Context ctx) {
        JoinPlan p = new JoinPlan();
        try {
            p.inv = Invite.decode(code);
            p.bundle = loadBundle(net, p.inv.bundle, ctx.bundles);
            Invite.checkAgainstBundle(p.inv, p.bundle);
        } catch (Refuse.BadInvite e) {
            throw new Refuse("invitation refused: " + e.getMessage());
        }
        p.mcdir = mcdir;
        p.target = guestTarget(mcdir, p.inv);
        Path d = p.target.dir;
        p.prev = State.read(d);
        if (p.prev == null && Files.isDirectory(d) && !Files2.children(d).isEmpty())
            throw new Refuse(d + " exists and was not made by this installer -- refusing to touch it");
        if (p.prev != null && (!"guest".equals(p.prev.get("role"))
                || !p.inv.hostUuid.equals(Json.mapOrEmpty(p.prev, "host").get("uuid"))))
            throw new Refuse(d + " belongs to another invitation -- refusing to touch it");
        p.specs = fileSpecs(p.bundle, p.inv.mc, p.inv.moddy, p.inv.worlds);
        return p;
    }

    public static void installJoin(JoinPlan p, Net net, Feedback fb, Context ctx) throws IOException {
        Invite.Invitation inv = p.inv;
        String vid = ctx.ensureGame(net, p.mcdir, inv.mc, inv.neo, false, fb);
        Path d = p.target.dir;
        Installed got = installFiles(d, p.specs, net, fb, p.prev, ctx.cache);
        moveOut(d, stale(p.prev, got.files), fb);
        Map<String, Object> entry = Json.obj("name", p.target.name, "type", "custom", "lastVersionId", vid,
                "gameDir", d.toString(), "icon", "Furnace");
        Map<String, Map<String, Object>> entries = new LinkedHashMap<>();
        entries.put(p.target.profile, entry);
        List<String> prob = Game.addProfiles(p.mcdir, entries, false, fb, ctx.checkLauncher);
        if (!prob.isEmpty()) throw new Refuse(String.join("; ", prob));
        List<Object> config = new ArrayList<>(List.of(Configs.applyPlayer(d, fb, p.prev)));
        State.write(d, Json.obj("role", "guest", "bundle", p.bundle.get("id"), "mc", inv.mc, "neoforge", inv.neo,
                "host", Json.obj("name", inv.hostName, "uuid", inv.hostUuid), "moddy", inv.moddy,
                "worlds", new ArrayList<Object>(inv.worlds), "profile", p.target.profile,
                "files", got.files,
                "replaced", mergeReplaced(p.prev, got.replaced), "config", config));
    }

    public static int join(Args a, Net net, Ask ask, Feedback fb, Context ctx) throws IOException {
        Path mcdir = a.minecraftDir != null ? Files2.expand(a.minecraftDir) : defaultMcdir();
        JoinPlan p = planJoin(a.code, mcdir, net, ctx);
        Invite.Invitation inv = p.inv;
        String hn = inv.hostName;
        fb.log("");
        fb.log("Invitation from " + hn + ": Minecraft " + inv.mc + ", NeoForge " + inv.neo + ", bundle " + p.bundle.get("id")
                + (p.prev != null ? " (already installed: this run repairs it)" : ""));
        for (Spec s : p.specs) fb.log("  " + s.name);
        fb.log("  into a new launcher profile \"" + p.target.name + "\", game folder " + p.target.dir);
        fb.log("  " + String.format(AUTOMODPACK_LINE, hn));
        for (String line : interimLines(p.bundle, inv.mc)) fb.log(line);
        if (inv.moddy == null)
            fb.log(!Json.truthy(Json.mapOrEmpty(Bundle.version(p.bundle, inv.mc), "moddy").get("release"))
                    ? "NOTE: " + noModdyLine(inv.mc) : "NOTE: " + hn + " plays without Moddy, so this install has none.");
        if (a.dryRun) {
            ctx.ensureGame(net, mcdir, inv.mc, inv.neo, true, fb);
            fb.log("--dry-run: nothing was written.");
            return 0;
        }
        if (!ask.confirm("Install it?", true)) throw new Refuse("stopped: nothing was written");
        installJoin(p, net, fb, ctx);
        fb.log("");
        for (String line : guestNext(p.target.name, hn)) fb.log(line);
        return 0;
    }

    // ── just Moddy (#22) ──────────────────────────────────────────────────────────────────────────────────────────

    public static final String SOLO_NAME = "Moddy";
    public static final String SOLO_LINE = "Just Moddy: no multiplayer mods (no e4all, Simple Voice Chat, AutoModpack or Moddy "
            + "Friends), and nothing connects to the friends lobby. Play on your own, or with others on your home network "
            + "(Open to LAN).";

    public static Target soloTarget(Path mcdir, String mc) {
        String pid = "moddy-solo-" + mc;
        return new Target(pid, SOLO_NAME, mcdir.resolve("instances").resolve(pid));
    }

    static List<Spec> soloSpecs(Map<String, Object> e) {
        Map<String, Object> p = Json.map(e.get("moddy"));
        return List.of(new Spec("moddy", (String) p.get("asset"), (String) p.get("url"), (Long) p.get("size"), "sha256",
                (String) p.get("sha256"), null));
    }

    /** Whether Play with friends works on {@code mc} too: "also Play with friends", or "Just Moddy only: why". */
    public static String soloNote(Map<String, Object> b, String mc) {
        return Bundle.friendsSupports(b, mc) ? "also Play with friends" : "Just Moddy only: " + Invite.whyUnsupported(b, mc);
    }

    /** A Minecraft version as Just Moddy's picker lists it. */
    public static String soloLabel(Map<String, Object> b, String mc) {
        Map<String, Object> e = Bundle.soloVersions(b).get(mc);
        return "Minecraft " + mc + " (NeoForge " + e.get("neoforge") + ", Moddy " + Json.map(e.get("moddy")).get("version")
                + ") -- " + soloNote(b, mc);
    }

    /**
     * Just Moddy's versions in the order its pickers list them: the ones that also have Play with friends (a family can
     * add friends there later), newest first, then the Just-Moddy-only ones, newest first.
     */
    public static List<String> soloOrder(Map<String, Object> b) {
        List<String> all = new ArrayList<>(Bundle.soloVersions(b).keySet()), order = new ArrayList<>();
        java.util.Collections.reverse(all);
        for (String mc : all) if (Bundle.friendsSupports(b, mc)) order.add(mc);
        for (String mc : all) if (!Bundle.friendsSupports(b, mc)) order.add(mc);
        return order;
    }

    static String pickSoloVersion(Args a, Ask ask, Map<String, Object> b) {
        Map<String, Map<String, Object>> so = Bundle.soloVersions(b);
        if (so.isEmpty()) throw new Refuse("bundle " + b.get("id") + " offers Just Moddy on no Minecraft version");
        if (a.mc != null) {
            if (Bundle.isBetaOnly(b, a.mc)) throw new Refuse(Bundle.betaOnlyLine(a.mc));
            if (!so.containsKey(a.mc))
                throw new Refuse("Just Moddy is not offered for Minecraft " + a.mc + ": bundle " + b.get("id")
                        + " pins no full Moddy release for it. Just Moddy is offered for " + String.join(", ", so.keySet()) + ".");
            return a.mc;
        }
        List<String> order = soloOrder(b), labels = new ArrayList<>();
        for (String mc : order) labels.add(soloLabel(b, mc));
        return ask.choose("Which Minecraft version?", order, labels, order.indexOf(Bundle.soloDefault(b)));
    }

    /** What a player does after {@code solo}. */
    public static List<String> soloNext(String name) {
        return List.of("Done. Next:",
                "  1. Open the Minecraft Launcher, pick the profile \"" + name + "\" and press Play (sign in if asked).",
                "  2. Open a world, or make a new one: Moddy the Wish Watch is part of the game.",
                "  To play with friends later, run this installer again and choose Play with friends: this profile stays as it is.");
    }

    /** Just Moddy's plan: the version, its pins, the target folder checked. */
    public static final class SoloPlan {
        public Map<String, Object> bundle, entry, prev;
        public String mc;
        public Path mcdir;
        public Target target;
        public List<Spec> specs;

        public String neoforge() {
            return (String) entry.get("neoforge");
        }

        public String moddy() {
            return (String) Json.map(entry.get("moddy")).get("version");
        }
    }

    public static SoloPlan planSolo(Map<String, Object> b, String mc, Path mcdir) {
        SoloPlan p = new SoloPlan();
        p.bundle = b;
        p.mc = mc;
        p.entry = Bundle.soloVersions(b).get(mc);
        if (p.entry == null && Bundle.isBetaOnly(b, mc)) throw new Refuse(Bundle.betaOnlyLine(mc));
        if (p.entry == null) throw new Refuse("Just Moddy is not offered for Minecraft " + mc + " by bundle " + b.get("id"));
        p.mcdir = mcdir;
        p.target = soloTarget(mcdir, mc);
        Path d = p.target.dir;
        p.prev = State.read(d);
        if (p.prev == null && Files.isDirectory(d) && !Files2.children(d).isEmpty())
            throw new Refuse(d + " exists and was not made by this installer -- refusing to touch it");
        if (p.prev != null && !"solo".equals(p.prev.get("role")))
            throw new Refuse(d + " belongs to another install -- refusing to touch it");
        p.specs = soloSpecs(p.entry);
        return p;
    }

    /** The plan in words, before anything is written (the command's lines; the window shows the same facts). */
    public static List<String> soloPlanLines(SoloPlan p) {
        List<String> out = new ArrayList<>();
        out.add("Just Moddy: Minecraft " + p.mc + ", NeoForge " + p.neoforge() + ", Moddy " + p.moddy() + ", bundle "
                + p.bundle.get("id") + (p.prev != null ? " (already installed: this run repairs it)" : ""));
        for (Spec s : p.specs) out.add("  " + s.name);
        out.add("  into a new launcher profile \"" + p.target.name + "\", game folder " + p.target.dir);
        out.add("  " + SOLO_LINE);
        return out;
    }

    public static void installSolo(SoloPlan p, Net net, Feedback fb, Context ctx) throws IOException {
        String vid = ctx.ensureGame(net, p.mcdir, p.mc, p.neoforge(), false, fb);
        Path d = p.target.dir;
        Installed got = installFiles(d, p.specs, net, fb, p.prev, ctx.cache);
        moveOut(d, stale(p.prev, got.files), fb);
        Map<String, Object> entry = Json.obj("name", p.target.name, "type", "custom", "lastVersionId", vid,
                "gameDir", d.toString(), "icon", "Furnace");
        Map<String, Map<String, Object>> entries = new LinkedHashMap<>();
        entries.put(p.target.profile, entry);
        List<String> prob = Game.addProfiles(p.mcdir, entries, false, fb, ctx.checkLauncher);
        if (!prob.isEmpty()) throw new Refuse(String.join("; ", prob));
        State.write(d, Json.obj("role", "solo", "bundle", p.bundle.get("id"), "mc", p.mc, "neoforge", p.neoforge(),
                "moddy", p.moddy(), "profile", p.target.profile, "files", got.files,
                "replaced", mergeReplaced(p.prev, got.replaced), "config", new ArrayList<Object>()));
    }

    /**
     * Just Moddy: NeoForge and Moddy only, in a new launcher profile "Moddy" with its own game folder; no multiplayer
     * mods. Running it again for the same version repairs it.
     */
    public static int solo(Args a, Net net, Ask ask, Feedback fb, Context ctx) throws IOException {
        Map<String, Object> b = loadBundle(net, a.bundle, ctx.bundles);
        String mc = pickSoloVersion(a, ask, b);
        Path mcdir = a.minecraftDir != null ? Files2.expand(a.minecraftDir) : defaultMcdir();
        SoloPlan p = planSolo(b, mc, mcdir);
        fb.log("");
        for (String line : soloPlanLines(p)) fb.log(line);
        if (a.dryRun) {
            ctx.ensureGame(net, mcdir, mc, p.neoforge(), true, fb);
            fb.log("--dry-run: nothing was written.");
            return 0;
        }
        if (!ask.confirm("Install it?", true)) throw new Refuse("stopped: nothing was written");
        installSolo(p, net, fb, ctx);
        fb.log("");
        for (String line : soloNext(p.target.name)) fb.log(line);
        return 0;
    }

    // ── repair and uninstall ──────────────────────────────────────────────────────────────────────────────────────

    /** Every folder this installer has installed into (a state file there), found the way repair finds them. */
    public static List<Path> installs(Path mcdir, List<Instances.Root> roots) {
        List<Path> cands = new ArrayList<>();
        for (Instances.Instance i : Instances.discover(mcdir, roots)) cands.add(i.gameDir);
        for (Path p : Files2.children(mcdir.resolve("instances"))) if (Files.isDirectory(p)) cands.add(p);
        Set<String> seen = new HashSet<>();
        List<Path> found = new ArrayList<>();
        for (Path c : cands) {
            String k = Files2.sameKey(c);
            if (!seen.contains(k) && Files.isRegularFile(State.path(c))) {
                seen.add(k);
                found.add(c);
            }
        }
        return found;
    }

    static Path findStateDir(Args a, Ask ask, Context ctx) {
        Path mcdirArg = a.minecraftDir == null ? null : Files2.expand(a.minecraftDir);
        if (a.instance != null) {
            Path d = Files2.expand(a.instance);
            Instances.Instance i = Instances.identify(d, mcdirArg, ctx.roots);
            List<Path> cands = new ArrayList<>();
            if (i != null) cands.add(i.gameDir);
            cands.add(d);
            for (Path c : cands) if (Files.isRegularFile(State.path(c))) return c;
            throw new Refuse(a.instance + ": this installer has installed nothing there (no " + State.NAME + ")");
        }
        Path mcdir = mcdirArg != null ? mcdirArg : defaultMcdir();
        List<Path> found = installs(mcdir, ctx.roots);
        if (found.isEmpty()) throw new Refuse("nothing installed by this installer was found; name the folder with --instance");
        if (found.size() > 1 && ask.yes) {
            StringBuilder s = new StringBuilder("several installs found; name one with --instance:");
            for (Path f : found) s.append("\n  ").append(f);
            throw new Refuse(s.toString());
        }
        List<String> labels = new ArrayList<>();
        for (Path f : found) labels.add(f.toString());
        return ask.choose("Which install?", found, labels, 0);
    }

    /** The files of an install that are missing or changed. */
    public static List<Spec> missing(Path d, Map<String, Object> st) {
        List<Spec> todo = new ArrayList<>();
        for (Spec s : specsFromState(st))
            if (!Files2.fileHas(d.resolve("mods").resolve(s.name), s.algo, s.hash)) todo.add(s);
        return todo;
    }

    public static Map<String, Object> readState(Path d) {
        return State.read(d);
    }

    /** The names of what repair would put back: missing or changed jars, then settings ({@link Configs#toFix}). */
    public static List<String> toRepair(Path d, Map<String, Object> st) throws IOException {
        List<String> names = new ArrayList<>();
        for (Spec s : missing(d, st)) names.add(s.name);
        names.addAll(Configs.toFix(d, st));
        return names;
    }

    /** Puts back what is missing or changed. -> how many files it put back. */
    public static int repairDir(Path d, Map<String, Object> st, Net net, Feedback fb, Path cache) throws IOException {
        List<Spec> todo = missing(d, st);
        int cfg = Configs.toFix(d, st).size();
        Map<String, Object> n = new LinkedHashMap<>(st);
        boolean write = false;
        if (!todo.isEmpty()) {
            Installed got = installFiles(d, todo, net, fb, st, cache);
            if (!got.replaced.isEmpty()) {
                n.put("replaced", mergeReplaced(st, got.replaced));
                write = true;
            }
        }
        List<Object> config = Configs.repair(d, st, fb);
        if (config != null) {
            n.put("config", config);
            write = true;
        }
        if (write) State.write(d, n);
        return todo.size() + cfg;
    }

    public static int repair(Args a, Net net, Ask ask, Feedback fb, Context ctx) throws IOException {
        Path d = findStateDir(a, ask, ctx);
        Map<String, Object> st = State.read(d);
        String no = unrepairable(newestBundleOrNull(net, ctx), st);
        if (no != null) throw new Refuse(no);
        List<String> names = toRepair(d, st);
        if (names.isEmpty()) {
            fb.log(d + ": every file is in place; nothing to do.");
            return 0;
        }
        fb.log(d + ": " + names.size() + " file(s) missing or changed: " + String.join(", ", names));
        if (a.dryRun) {
            fb.log("--dry-run: nothing was written.");
            return 0;
        }
        repairDir(d, st, net, fb, ctx.cache);
        fb.log("Repaired.");
        return 0;
    }

    static void moveOut(Path gameDir, List<Map<String, Object>> files, Feedback fb) throws IOException {
        Path out = gameDir.resolve(REMOVED);
        for (Map<String, Object> f : files) {
            String name = (String) f.get("name");
            Path p = gameDir.resolve("mods").resolve(name);
            if (!Files.isRegularFile(p)) continue;
            Files.createDirectories(out);
            Path dest = out.resolve(name);
            for (int n = 1; Files2.exists(dest); n++) dest = out.resolve(name + "." + n);
            Files2.replace(p, dest);
            fb.log("  moved " + name + " to " + REMOVED + "/");
        }
    }

    /** Each jar the state file says this installer moved to mods-replaced/ goes back, when that is safe. */
    static void restoreReplaced(Path gameDir, List<Object> rec, Feedback fb) throws IOException {
        for (Object ro : rec) {
            Map<String, Object> r = Json.map(ro);
            String name = (String) r.get("name");
            Path src = gameDir.resolve(REPLACED).resolve(name), dest = gameDir.resolve("mods").resolve(name);
            if (!Files.isRegularFile(src)) fb.log("  " + name + " is no longer in " + REPLACED + "/: not put back");
            else if (!Files2.hashFile(src, "sha256").equals(r.get("sha256")))
                fb.log("  " + REPLACED + "/" + name + " has changed since it was moved there: left where it is");
            else if (Files2.exists(dest)) fb.log("  mods/" + name + " already exists: " + REPLACED + "/" + name + " left where it is");
            else {
                Files.createDirectories(dest.getParent());
                Files2.replace(src, dest);
                fb.log("  put back " + name + " (from " + REPLACED + "/)");
            }
        }
    }

    /** What uninstall will do, said before it does it. */
    public static List<String> uninstallPlan(Path d, Map<String, Object> st) {
        List<String> out = new ArrayList<>();
        long ours = Json.list(st.get("files")).stream().filter(f -> Json.truthy(Json.map(f).getOrDefault("ours", true))).count();
        out.add(d + ": moving " + ours + " file(s) this installer put there to " + REMOVED + "/; nothing else is touched.");
        List<Object> rec = st.get("replaced") == null ? null : Json.list(st.get("replaced"));
        if (rec == null)
            out.add("This install's record holds no list of the jars it moved to " + REPLACED + "/ (an older installer wrote it), "
                    + "so none is put back: if you want one back, move it from " + d.resolve(REPLACED) + " into mods/ yourself.");
        else if (!rec.isEmpty()) {
            List<String> n = new ArrayList<>();
            for (Object r : rec) n.add((String) Json.map(r).get("name"));
            out.add("Then it puts back the " + rec.size() + " jar(s) it moved to " + REPLACED + "/: " + String.join(", ", n) + ".");
        }
        return out;
    }

    public static void uninstallDir(Path d, Map<String, Object> st, Feedback fb) throws IOException {
        List<Map<String, Object>> ours = new ArrayList<>();
        for (Object fo : Json.list(st.get("files"))) {
            Map<String, Object> f = Json.map(fo);
            if (Json.truthy(f.getOrDefault("ours", true))) ours.add(f);
        }
        moveOut(d, ours, fb);
        List<Object> rec = st.get("replaced") == null ? List.of() : Json.list(st.get("replaced"));
        restoreReplaced(d, rec, fb);
        Configs.uninstall(d, st, fb);
        Files.delete(State.path(d));
        boolean solo = "solo".equals(st.get("role"));
        if ((solo || "guest".equals(st.get("role"))) && Json.truthy(st.get("profile")))
            fb.log("The launcher profile stays: delete \"" + (solo ? SOLO_NAME : "Play with " + Json.mapOrEmpty(st, "host").get("name"))
                    + "\" in the Minecraft Launcher if you no longer want it (its game folder, with any worlds, is " + d + ").");
    }

    public static int uninstall(Args a, Net net, Ask ask, Feedback fb, Context ctx) throws IOException {
        Path d = findStateDir(a, ask, ctx);
        Map<String, Object> st = State.read(d);
        for (String line : uninstallPlan(d, st)) fb.log(line);
        if (a.dryRun) {
            fb.log("--dry-run: nothing was written.");
            return 0;
        }
        if (!ask.confirm("Uninstall?", true)) throw new Refuse("stopped: nothing was changed");
        uninstallDir(d, st, fb);
        fb.log("Uninstalled.");
        return 0;
    }

    // ── the friends list ──────────────────────────────────────────────────────────────────────────────────────────

    /** friends list | add NAME | remove NAME-OR-UUID ({@link FriendList}). {@code a.friendsFile}: null for this user's. */
    public static int friends(Args a, Net net, Feedback fb) {
        Path path = a.friendsFile != null ? Path.of(a.friendsFile) : FriendList.defaultPath();
        if ("list".equals(a.action)) {
            if (a.who != null) throw new Refuse("friends list takes no name (got " + Json.repr(a.who) + ")");
            for (String line : friendsLines(FriendList.read(path), path)) fb.log(line);
            return 0;
        }
        if (a.who == null)
            throw new Refuse("friends " + a.action + " needs a friend's Java name: friends " + a.action + " NAME");
        if ("add".equals(a.action)) {
            Map<String, Object> who = javaAccount(net, Invite.pyStrip(a.who), "their");
            String n = (String) who.get("name");
            fb.log(addedLine(FriendList.add(path, (String) who.get("uuid"), n, null), n));
            return 0;
        }
        Map<String, Object> e = FriendList.remove(path, a.who);
        if (e == null) throw new Refuse(Json.repr(Invite.pyStrip(a.who)) + " is not on your friends list");
        fb.log(removedLine(e));
        return 0;
    }

    /** What adding {@code n} said ({@link FriendList#add}'s answer {@code got}), on the command line and in the window. */
    public static String addedLine(String[] got, String n) {
        return got[0].equals("added") ? "Added " + n + " to your friends."
                : got[0].equals("already") ? n + " is already on your friends list."
                : n + " is already on your friends list (as " + got[1] + "): the name is updated.";
    }

    public static String removedLine(Map<String, Object> e) {
        return "Removed " + e.get("name") + " from your friends.";
    }

    /** {@code friends list}'s words. */
    public static List<String> friendsLines(Map<String, Object> doc, Path path) {
        List<Map<String, Object>> fl = FriendList.ordered(doc);
        List<String> out = new ArrayList<>();
        if (fl.isEmpty()) {
            out.add("Your friends list is empty: add a friend by their Java name with: friends add NAME");
        } else {
            out.add("Your friends (" + fl.size() + "): only they can join the games you host.");
            for (Map<String, Object> f : fl) out.add("  " + f.get("name") + "  " + f.get("uuid"));
        }
        out.add("(kept in " + path + ")");
        return out;
    }

    static void unchecked(IOException e) {
        throw new UncheckedIOException(e);
    }
}
