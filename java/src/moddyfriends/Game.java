package moddyfriends;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A guest's game: Minecraft's own files, the Launcher's Java, NeoForge, and the launcher profile -- what the vendored
 * player-install's ensure_game() and add_profile() do (vendor/mmvu: real-install.py, install-port.py), in the same
 * folders, so either tool repairs the other's install. NeoForge's installer runs headless with the Java running this
 * installer; the Launcher's Java is put where the Launcher keeps it, for the game.
 */
public final class Game {
    public static final String VERSION_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    public static final String RUNTIME_MANIFEST = "https://launchermeta.mojang.com/v1/products/java-runtime/"
            + "2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
    public static final String OBJECTS = "https://resources.download.minecraft.net";
    public static final String NEO_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge";
    static final int FETCH_JOBS = 16;
    static final byte[] MINIMAL_PROFILES = "{\"profiles\":{},\"settings\":{},\"version\":3}\n".getBytes(StandardCharsets.UTF_8);
    static final Pattern LAUNCHER_PROC = Pattern.compile("Minecraft Launcher|minecraft-launcher|MinecraftLauncher\\.exe",
            Pattern.CASE_INSENSITIVE);

    private Game() {}

    /** Mojang's names for an OS/arch (version JSON rules) and the Launcher's runtime folder for it. */
    public static final class Plat {
        public final String os, arch, runtimeDir;

        public Plat(String os, String arch) {
            this.os = os;
            this.arch = arch;
            Map<String, String> m = Map.of("osx/arm64", "mac-os-arm64", "osx/x86_64", "mac-os", "linux/x86_64", "linux",
                    "linux/x86", "linux-i386", "windows/x86_64", "windows-x64", "windows/arm64", "windows-arm64",
                    "windows/x86", "windows-x86");
            this.runtimeDir = m.getOrDefault(os + "/" + arch, "linux");
        }

        public static Plat host() {
            String m = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
            String arch = Map.of("arm64", "arm64", "aarch64", "arm64", "x86_64", "x86_64", "amd64", "x86_64", "i386", "x86",
                    "i686", "x86", "x86", "x86").getOrDefault(m, m);
            return new Plat(Files2.isMac() ? "osx" : Files2.isWindows() ? "windows" : "linux", arch);
        }
    }

    /** Mojang's rule evaluation: the last matching rule wins; a rule naming a launcher feature never matches. */
    static boolean allowed(List<Object> rules, Plat plat) {
        if (rules == null || rules.isEmpty()) return true;
        boolean ok = false;
        for (Object ro : rules) {
            Map<String, Object> r = Json.map(ro);
            if (r == null || Json.truthy(r.get("features"))) continue;
            Map<String, Object> o = Json.mapOrEmpty(r, "os");
            if (o.containsKey("name") && !plat.os.equals(o.get("name"))) continue;
            if (o.containsKey("arch") && !plat.arch.equals(o.get("arch"))) continue;
            if (o.containsKey("version")) continue;
            ok = "allow".equals(r.get("action"));
        }
        return ok;
    }

    /** A file the Launcher folder lacks. */
    public static final class Need {
        public final String kind, url, rel, sha1;
        public final long size;

        Need(String kind, String url, String rel, String sha1, long size) {
            this.kind = kind;
            this.url = url;
            this.rel = rel;
            this.sha1 = sha1;
            this.size = size;
        }
    }

    static long num(Object o) {
        return o instanceof Long ? (Long) o : o instanceof Double ? ((Double) o).longValue() : 0;
    }

    static boolean sizeIs(Path p, long size) {
        try {
            return Files.isRegularFile(p) && Files.size(p) == size;
        } catch (IOException e) {
            return false;
        }
    }

    /** What the Launcher folder lacks for vanilla {@code mc}; {@code meta[0]} gets its version JSON. */
    public static List<Need> vanillaNeeds(Path mcdir, String mc, Net net, Plat plat, Object[] meta) throws IOException {
        Map<String, Object> man = Json.map(net.json(VERSION_MANIFEST));
        Map<String, Object> entry = null;
        for (Object vo : Json.list(man.get("versions"))) {
            Map<String, Object> v = Json.map(vo);
            if (v != null && mc.equals(v.get("id"))) {
                entry = v;
                break;
            }
        }
        if (entry == null) throw new Refuse(mc + " is not in Mojang's version manifest");
        Path vj = mcdir.resolve("versions").resolve(mc).resolve(mc + ".json");
        Map<String, Object> m = Json.map(net.json((String) entry.get("url")));
        meta[0] = m;
        List<Need> need = new ArrayList<>();
        if (!Files2.fileHas(vj, "sha1", (String) entry.get("sha1")))
            need.add(new Need("version json", (String) entry.get("url"), "versions/" + mc + "/" + mc + ".json",
                    (String) entry.get("sha1"), 0));
        Map<String, Object> c = Json.map(Json.map(m.get("downloads")).get("client"));
        if (!sizeIs(mcdir.resolve("versions").resolve(mc).resolve(mc + ".jar"), num(c.get("size"))))
            need.add(new Need("client jar", (String) c.get("url"), "versions/" + mc + "/" + mc + ".jar", (String) c.get("sha1"),
                    num(c.get("size"))));
        return need;      // only what NeoForge's installer needs: the Launcher fetches the rest on first play
    }

    /** The Launcher's Java for {@code component} in {@code mcdir}, or null. */
    public static Path javaExe(Path mcdir, String component, Plat plat) {
        Path base = mcdir.resolve("runtime").resolve(component).resolve(plat.runtimeDir).resolve(component);
        String exe = plat.os.equals("windows") ? "java.exe" : "java";
        for (Path c : new Path[]{base.resolve("jre.bundle/Contents/Home/bin").resolve(exe), base.resolve("bin").resolve(exe)})
            if (Files.isRegularFile(c)) return c;
        return null;
    }

    public static int javaMajorDefault(String mc) {
        return mc.split("\\.")[0].equals("1") ? 21 : 25;
    }

    /** Fetches every item, {@code FETCH_JOBS} at a time, into place only once its sha1 matches. -> the failures. */
    static List<String> fetchAll(List<Object[]> items, Net net, Feedback fb, String label) {
        ExecutorService pool = Executors.newFixedThreadPool(FETCH_JOBS, r -> {
            Thread t = new Thread(r, "moddy-friends-fetch");
            t.setDaemon(true);
            return t;
        });
        AtomicLong done = new AtomicLong();
        List<String> bad = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> fs = new ArrayList<>();
        for (Object[] it : items)
            fs.add(pool.submit(() -> {
                try {
                    fb.checkCancel();
                    downloadTo((String) it[0], (Path) it[1], (String) it[2], net);
                } catch (Refuse.Cancelled e) {
                    throw e;
                } catch (Exception e) {
                    bad.add(it[1] + ": " + e.getMessage());
                }
                fb.progress(label, done.incrementAndGet(), items.size());
                return null;
            }));
        try {
            for (Future<?> f : fs) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    if (e.getCause() instanceof Refuse.Cancelled) throw (Refuse.Cancelled) e.getCause();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refuse.Cancelled();
        } finally {
            pool.shutdownNow();
        }
        return bad;
    }

    /** Into place only once verified; a partial or mismatched file is never left at dest. */
    static void downloadTo(String url, Path dest, String sha1, Net net) throws IOException {
        Files.createDirectories(dest.getParent());
        byte[] data = net.get(url, Net.MAX_FILE);
        if (sha1 != null && !Files2.hash(data, "sha1").equals(sha1)) throw new IOException("sha1 mismatch for " + url);
        Files2.writeAtomic(dest, data);
    }

    /** Mojang's Java runtime {@code component} into the Launcher's runtime folder. */
    static void installRuntime(Path mcdir, String component, Net net, Plat plat, Feedback fb) throws IOException {
        Path base = mcdir.resolve("runtime").resolve(component).resolve(plat.runtimeDir).resolve(component);
        Map<String, Object> all = Json.map(net.json(RUNTIME_MANIFEST));
        List<Object> rel = Json.list(Json.mapOrEmpty(all, plat.runtimeDir).get(component));
        if (rel == null || rel.isEmpty()) throw new Refuse("Mojang has no " + component + " runtime for " + plat.runtimeDir);
        String url = (String) Json.map(Json.map(rel.get(0)).get("manifest")).get("url");
        Map<String, Object> files = new TreeMap<>(Json.mapOrEmpty(Json.map(net.json(url)), "files"));
        List<Object[]> todo = new ArrayList<>();
        for (Map.Entry<String, Object> e : files.entrySet()) {
            Path p = safeChild(base, e.getKey());
            Map<String, Object> f = Json.map(e.getValue());
            if ("directory".equals(f.get("type"))) Files.createDirectories(p);
            else if ("file".equals(f.get("type"))) {
                Map<String, Object> raw = Json.map(Json.map(f.get("downloads")).get("raw"));
                if (!sizeIs(p, num(raw.get("size")))) todo.add(new Object[]{raw.get("url"), p, raw.get("sha1")});
            }
        }
        fb.log("  fetching the Launcher's Java (" + component + "): " + todo.size() + " file(s)");
        List<String> bad = fetchAll(todo, net, fb, "The Launcher's Java");
        if (!bad.isEmpty()) throw new Refuse(bad.size() + " " + component + " file(s) failed, e.g. " + bad.get(0));
        if (!plat.os.equals("windows")) {
            for (Map.Entry<String, Object> e : files.entrySet()) {
                Map<String, Object> f = Json.map(e.getValue());
                Path p = safeChild(base, e.getKey());
                if ("file".equals(f.get("type")) && Json.truthy(f.get("executable"))) p.toFile().setExecutable(true, false);
                if ("link".equals(f.get("type")) && !Files.exists(p) && !Files.isSymbolicLink(p)) {
                    Files.createDirectories(p.getParent());
                    try {
                        Files.createSymbolicLink(p, Path.of((String) f.get("target")));
                    } catch (UnsupportedOperationException | IOException ex) {
                        fb.log("  could not link " + e.getKey() + " (" + ex.getMessage() + ")");
                    }
                }
            }
        }
        fb.log("  Java runtime " + component + ": " + todo.size() + " file(s) fetched into " + base);
    }

    /** {@code base/rel}, refused when {@code rel} would leave {@code base} (a manifest is read from the network). */
    static Path safeChild(Path base, String rel) throws IOException {
        Path p = base.resolve(rel).normalize();
        if (!p.startsWith(base.normalize()) || rel.contains("..") || Path.of(rel).isAbsolute())
            throw new IOException("a runtime file outside its folder: " + rel);
        return p;
    }

    // ── NeoForge ──────────────────────────────────────────────────────────────────────────────────────────────────

    /** install-port's vkey: the numbers in a version, in order. */
    static List<Long> vkey(String name) {
        String s = (name == null ? "" : name).replaceAll("(?:neoforge|forge)-?1\\.\\d+(?:\\.\\d+)?|mc1\\.\\d+(?:\\.\\d+)?|\\+1\\.\\d+(?:\\.\\d+)?", "");
        List<Long> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+").matcher(s);
        while (m.find()) out.add(Long.parseLong(m.group().length() > 18 ? m.group().substring(0, 18) : m.group()));
        return out;
    }

    static final Comparator<String> VKEY = (a, b) -> {
        List<Long> x = vkey(a), y = vkey(b);
        for (int k = 0; k < Math.min(x.size(), y.size()); k++) {
            int c = Long.compare(x.get(k), y.get(k));
            if (c != 0) return c;
        }
        return Integer.compare(x.size(), y.size());
    };

    /** Whether NeoForge {@code v}'s installer FINISHED: its version file and the client it builds are there. */
    static boolean neoforgeComplete(Path mcdir, String v) {
        Path lib = mcdir.resolve("libraries/net/neoforged");
        if (!Files.isRegularFile(mcdir.resolve("versions").resolve("neoforge-" + v).resolve("neoforge-" + v + ".json")))
            return false;
        if (Files.isRegularFile(lib.resolve("neoforge").resolve(v).resolve("neoforge-" + v + "-client.jar"))) return true;
        return !Files2.jars(lib.resolve("minecraft-client-patched").resolve(v)).isEmpty();
    }

    /** The installed NeoForge of v's line that is v or newer and whose install finished, else null. */
    public static String neoforgeInstalled(Path mcdir, String v) {
        String line = v.substring(0, v.lastIndexOf('.'));
        List<String> have = new ArrayList<>();
        for (Path p : Files2.children(mcdir.resolve("versions"))) {
            String n = p.getFileName().toString();
            if (n.startsWith("neoforge-" + line + ".") && neoforgeComplete(mcdir, n.substring("neoforge-".length())))
                have.add(n.substring("neoforge-".length()));
        }
        have.sort(VKEY);
        String best = null;
        for (String h : have) if (VKEY.compare(h, v) >= 0) best = h;
        return best;
    }

    /** The Java this installer runs on: NeoForge's installer runs on it too. */
    public static Path selfJava() {
        Path home = Path.of(System.getProperty("java.home"));
        Path exe = home.resolve("bin").resolve(Files2.isWindows() ? "java.exe" : "java");
        return Files.isRegularFile(exe) ? exe : Path.of(ProcessHandle.current().info().command().orElse("java"));
    }

    /** Runs NeoForge's installer: a seam the tests replace. -> (exit code, its output). */
    public interface Runner {
        Object[] run(List<String> argv, Path cwd, Feedback fb) throws IOException;
    }

    public static final Runner PROCESS = (argv, cwd, fb) -> {
        Process p = new ProcessBuilder(argv).directory(cwd.toFile()).redirectErrorStream(true).start();
        p.getOutputStream().close();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread pump = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                in.transferTo(new OutputStream() {
                    @Override
                    public void write(int b) {
                        synchronized (out) {
                            if (out.size() < (4 << 20)) out.write(b);
                        }
                    }

                    @Override
                    public void write(byte[] b, int off, int len) {
                        synchronized (out) {
                            if (out.size() < (4 << 20)) out.write(b, off, Math.min(len, (4 << 20) - out.size()));
                        }
                    }
                });
            } catch (IOException e) {
                // the process ended
            }
        }, "neoforge-installer-output");
        pump.setDaemon(true);
        pump.start();
        try {
            long until = System.nanoTime() + TimeUnit.MINUTES.toNanos(30);
            while (!p.waitFor(1, TimeUnit.SECONDS)) {
                try {
                    fb.checkCancel();
                } catch (Refuse.Cancelled e) {
                    p.destroyForcibly();
                    throw e;
                }
                if (System.nanoTime() > until) {
                    p.destroyForcibly();
                    return new Object[]{-1, "it ran for 30 minutes and was stopped"};
                }
            }
            pump.join(5000);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new Refuse.Cancelled();
        }
        synchronized (out) {
            return new Object[]{p.exitValue(), out.toString(StandardCharsets.UTF_8)};
        }
    };

    /** NeoForge {@code v} with its own installer, headless, into {@code mcdir}. -> problems (empty when installed). */
    static List<String> installNeoforge(String v, Path mcdir, Net net, Runner runner, Feedback fb) throws IOException {
        List<String> problems = new ArrayList<>();
        String url = NEO_MAVEN + "/" + v + "/neoforge-" + v + "-installer.jar";
        if (!Files.isRegularFile(mcdir.resolve("launcher_profiles.json"))) {
            problems.add("NeoForge " + v + " not installed: " + mcdir + " has no launcher_profiles.json -- open the "
                    + "Minecraft Launcher once (it creates it), then run this again");
            return problems;
        }
        byte[] data;
        String want;
        try {
            data = net.get(url, 256L << 20, n -> fb.progress("NeoForge's installer", n, 0));
            want = new String(net.get(url + ".sha256", 4096), StandardCharsets.UTF_8).trim().split("\\s+")[0];
        } catch (IOException e) {
            problems.add("NeoForge " + v + ": download failed (" + e.getMessage() + ")");
            return problems;
        }
        if (!Files2.hash(data, "sha256").equals(want)) {
            problems.add("NeoForge " + v + ": the installer's sha256 does not match the maven's -- not run");
            return problems;
        }
        Path t = Files.createTempDirectory("moddy-friends-neoforge-");
        try {
            Path jar = t.resolve("neoforge-" + v + "-installer.jar");
            Files.write(jar, data);
            fb.log("  running NeoForge " + v + "'s installer (it fetches its own libraries: a few minutes)");
            fb.progress("NeoForge's installer", 0, 0);
            Object[] r = runner.run(List.of(selfJava().toString(), "-jar", jar.toString(), "--install-client", mcdir.toString()),
                    t, fb);
            if ((Integer) r[0] != 0 || neoforgeInstalled(mcdir, v) == null) {
                String o = ((String) r[1]).strip();
                problems.add("NeoForge " + v + ": its installer failed: " + (o.length() > 400 ? o.substring(o.length() - 400) : o));
            }
        } finally {
            deleteTree(t);
        }
        return problems;
    }

    static void deleteTree(Path p) {
        try (var s = Files.walk(p)) {
            s.sorted(Comparator.reverseOrder()).forEach(x -> {
                try {
                    Files.deleteIfExists(x);
                } catch (IOException e) {
                    // a temp file: the OS cleans it later
                }
            });
        } catch (IOException e) {
            // nothing to delete
        }
    }

    /** The Minecraft Launcher's process id, when it is running (it rewrites its profiles file), else null. */
    public static String launcherRunning() {
        long me = ProcessHandle.current().pid();
        for (ProcessHandle h : (Iterable<ProcessHandle>) ProcessHandle.allProcesses()::iterator) {
            if (h.pid() == me) continue;
            ProcessHandle.Info i = h.info();
            String cmd = i.commandLine().orElse(i.command().orElse(""));
            if (LAUNCHER_PROC.matcher(cmd).find() && !cmd.contains("real-install") && !cmd.contains("moddy-friends"))
                return String.valueOf(h.pid());
        }
        return null;
    }

    /** The minimal launcher_profiles.json NeoForge's installer needs, only when there is none. -> written. */
    static boolean ensureLauncherProfiles(Path mcdir) throws IOException {
        Path lp = mcdir.resolve("launcher_profiles.json");
        if (Files.exists(lp)) return false;
        Files.createDirectories(mcdir);
        try {
            Files.write(lp, MINIMAL_PROFILES, java.nio.file.StandardOpenOption.CREATE_NEW);
        } catch (java.nio.file.FileAlreadyExistsException e) {
            return false;
        }
        return true;
    }

    /** A 21.x NeoForge version launches with versions/&lt;id&gt;/&lt;id&gt;.jar, a copy of the client jar. */
    static void ensureVersionJar(Path mcdir, String vid, String mc) throws IOException {
        Path vj = mcdir.resolve("versions").resolve(vid).resolve(vid + ".json");
        if (!Files.isRegularFile(vj)) return;
        Map<String, Object> d = Json.map(Json.parse(Files2.readText(vj)));
        if (d != null && String.valueOf(d.getOrDefault("mainClass", "")).startsWith("net.neoforged.fml.startup")) return;
        Path jar = mcdir.resolve("versions").resolve(vid).resolve(vid + ".jar");
        Path base = mcdir.resolve("versions").resolve(mc).resolve(mc + ".jar");
        if (!Files.isRegularFile(jar) && Files.isRegularFile(base)) Files.copy(base, jar);
    }

    /**
     * Vanilla's version file and client jar, the Launcher's Java and NeoForge {@code neo} (player-install ensure_game).
     * -> the version id to play.
     */
    public static String ensureGame(Net net, Plat plat, Path mcdir, String mc, String neo, boolean dry, Feedback fb,
                                    Runner runner) throws IOException {
        Object[] meta = new Object[1];
        List<Need> need = vanillaNeeds(mcdir, mc, net, plat, meta);
        Map<String, Object> jv = Json.mapOrEmpty(Json.map(meta[0]), "javaVersion");
        String comp = Json.str(jv.get("component"));
        if (comp == null || comp.isEmpty()) {
            long major = jv.get("majorVersion") instanceof Long ? (Long) jv.get("majorVersion") : javaMajorDefault(mc);
            comp = major >= 25 ? "java-runtime-epsilon" : "java-runtime-delta";
        }
        String have = neoforgeInstalled(mcdir, neo);
        if (dry) {
            fb.log(need.isEmpty() ? "  Minecraft files: present" : "  would fetch " + need.size() + " Minecraft file(s)");
            fb.log(javaExe(mcdir, comp, plat) != null ? "  Java: present" : "  would fetch the Launcher's Java (" + comp + ")");
            fb.log(have != null ? "  NeoForge " + have + " is installed" : "  would install NeoForge " + neo + " (its installer, headless)");
            return "neoforge-" + (have != null ? have : neo);
        }
        if (!need.isEmpty()) {
            List<Object[]> items = new ArrayList<>();
            for (Need n : need) items.add(new Object[]{n.url, mcdir.resolve(n.rel), n.sha1});
            List<String> bad = fetchAll(items, net, fb, "Minecraft's files");
            if (!bad.isEmpty()) throw new Refuse(bad.size() + " Minecraft file(s) could not be fetched, e.g. " + bad.get(0));
            fb.log("  fetched " + need.size() + " Minecraft file(s)");
        }
        if (javaExe(mcdir, comp, plat) == null) installRuntime(mcdir, comp, net, plat, fb);
        if (have == null) {
            String pid = launcherRunning();
            if (pid != null)
                throw new Refuse("the Minecraft Launcher is running (pid " + pid + "): close it and run this again (installing "
                        + "NeoForge edits its profiles file)");
            Path lp = mcdir.resolve("launcher_profiles.json");
            boolean made = ensureLauncherProfiles(mcdir);
            byte[] keep = Files.readAllBytes(lp);
            List<String> prob;
            try {
                prob = installNeoforge(neo, mcdir, net, runner, fb);
            } finally {
                Files.write(lp, keep);      // the installer's own "NeoForge" profile edit is undone: ours is added below
            }
            if (made) fb.log("  wrote a minimal " + lp + " (no Minecraft Launcher has run here yet)");
            if (!prob.isEmpty()) throw new Refuse(String.join("; ", prob));
            have = neoforgeInstalled(mcdir, neo);
            fb.log("  NeoForge " + have + " installed");
        }
        String vid = "neoforge-" + have;
        ensureVersionJar(mcdir, vid, mc);
        return vid;
    }

    // ── the launcher's profiles ───────────────────────────────────────────────────────────────────────────────────

    /** Profiles into launcher_profiles.json (after a backup); nothing else in it changes. -> problems. */
    public static List<String> addProfiles(Path mcdir, Map<String, Map<String, Object>> entries, boolean dry, Feedback fb,
                                           boolean checkLauncher) throws IOException {
        Path f = mcdir.resolve("launcher_profiles.json");
        if (!Files.isRegularFile(f)) return List.of(f + " is not there -- open the Minecraft Launcher once, then run this again");
        String pid = checkLauncher ? launcherRunning() : null;
        if (pid != null)
            return List.of("the Minecraft Launcher is running (pid " + pid + "); it rewrites launcher_profiles.json -- close it "
                    + "and run this again");
        String raw = Files2.readText(f);
        Map<String, Object> d;
        try {
            d = Json.map(Json.parse(raw));
        } catch (Json.JsonError e) {
            return List.of(f + " is not readable JSON: open the Minecraft Launcher once (it rewrites it), then run this again");
        }
        if (d == null) return List.of(f + " is not a profiles file");
        Map<String, Object> profs = Json.map(d.get("profiles"));
        if (profs == null) {
            profs = new LinkedHashMap<>();
            d.put("profiles", profs);
        }
        String now = ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.000'Z'"));
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : entries.entrySet()) {
            Map<String, Object> cur = Json.map(profs.get(e.getKey()));
            if (cur == null) cur = new LinkedHashMap<>();
            boolean differs = false;
            for (Map.Entry<String, Object> x : e.getValue().entrySet())
                if (!java.util.Objects.equals(cur.get(x.getKey()), x.getValue())) differs = true;
            if (differs) {
                Map<String, Object> n = new LinkedHashMap<>(cur);
                n.putAll(e.getValue());
                n.put("created", cur.getOrDefault("created", now));
                n.put("lastUsed", cur.getOrDefault("lastUsed", now));
                profs.put(e.getKey(), n);
                changed.add(e.getKey());
            }
        }
        if (changed.isEmpty()) {
            fb.log("  launcher profiles: already there");
            return List.of();
        }
        if (dry) {
            fb.log("  would add/update launcher profiles: " + String.join(", ", changed));
            return List.of();
        }
        Path bak = f.resolveSibling("launcher_profiles.json.mmvu-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".bak");
        Files.writeString(bak, raw, StandardCharsets.UTF_8);
        Files2.writeAtomic(f, Json.prettyInOrder(d).getBytes(StandardCharsets.UTF_8));
        fb.log("  launcher profiles added/updated: " + String.join(", ", changed) + " (backup " + bak.getFileName() + ")");
        return List.of();
    }

    // ── mods/ ─────────────────────────────────────────────────────────────────────────────────────────────────────

    /** A jar to place: its name, sha256 and mod ids. */
    public static final class Jar {
        public final String name, sha256;
        public final List<String> modids;

        public Jar(String name, String sha256, List<String> modids) {
            this.name = name;
            this.sha256 = sha256;
            this.modids = modids;
        }
    }

    /** Each jar into mods/; a jar of the same mod id moved to mods-replaced/; nothing else touched (player-install). */
    public static void place(Path modsDir, List<Jar> jars, Map<String, byte[]> data, Feedback fb) throws IOException {
        Files.createDirectories(modsDir);
        Set<String> want = new HashSet<>(), names = new HashSet<>();
        for (Jar j : jars) {
            want.addAll(j.modids);
            names.add(j.name);
        }
        for (Path p : Files2.jars(modsDir)) {
            if (names.contains(p.getFileName().toString())) continue;
            List<String> ids;
            try {
                ids = Files2.jarModids(p);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (ids.stream().anyMatch(want::contains)) {
                Path rep = modsDir.getParent().resolve("mods-replaced");
                Files.createDirectories(rep);
                Files2.replace(p, rep.resolve(p.getFileName()));
                fb.log("  replaced " + p.getFileName() + " (moved to mods-replaced/)");
            }
        }
        for (Jar j : jars) {
            Path d = modsDir.resolve(j.name);
            if (Files2.fileHas(d, "sha256", j.sha256)) {
                fb.log("  " + j.name + ": already there");
                continue;
            }
            Files2.writeAtomic(d, data.get(j.name));
            fb.log("  + " + j.name);
        }
    }
}
