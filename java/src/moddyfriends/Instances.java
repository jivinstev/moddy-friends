package moddyfriends;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The host's NeoForge instances: where they are, which launcher made them, their Minecraft and NeoForge versions
 * (moddy_friends/instances.py). Read only: nothing here writes a launcher's files.
 * <ul>
 * <li>official launcher: launcher_profiles.json, a profile whose lastVersionId is {@code neoforge-<version>};</li>
 * <li>Prism / MultiMC: &lt;instance&gt;/mmc-pack.json, components net.minecraft and net.neoforged;</li>
 * <li>Modrinth App: &lt;profile&gt;/profile.json (older versions), else the app's app.db, read with {@link Sqlite};</li>
 * <li>CurseForge: &lt;instance&gt;/minecraftinstance.json, gameVersion and baseModLoader.name {@code neoforge-<version>}.</li>
 * </ul>
 */
public final class Instances {
    private Instances() {}

    /** One instance. {@code profile} is the official launcher's profile id, else null. */
    public static final class Instance {
        public final String launcher, name, mc, neoforge, profile;
        public final Path gameDir;

        public Instance(String launcher, String name, Path gameDir, String mc, String neoforge, String profile) {
            this.launcher = launcher;
            this.name = name;
            this.gameDir = gameDir;
            this.mc = mc;
            this.neoforge = neoforge;
            this.profile = profile;
        }

        public String describe() {
            return name + "  (" + launcher + "; Minecraft " + mc + ", NeoForge " + neoforge + "; " + gameDir + ")";
        }

        @Override
        public String toString() {
            return describe();
        }
    }

    /** (launcher, folder whose children are instances). */
    public static final class Root {
        public final String launcher;
        public final Path dir;

        public Root(String launcher, Path dir) {
            this.launcher = launcher;
            this.dir = dir;
        }
    }

    static Path home() {
        return Path.of(System.getProperty("user.home"));
    }

    static Path appdata() {
        String a = System.getenv("APPDATA");
        return a != null && !a.isEmpty() ? Path.of(a) : home().resolve("AppData/Roaming");
    }

    /** The official launcher's folder on this system (find-minecraft.py official_default). */
    public static Path officialDefault() {
        if (Files2.isMac()) return home().resolve("Library/Application Support/minecraft");
        if (Files2.isWindows()) return appdata().resolve(".minecraft");
        return home().resolve(".minecraft");
    }

    /** The third-party launchers' instance folders on this system (find-minecraft.py launcher_instance_roots). */
    public static List<Root> launcherRoots() {
        List<Root> r = new ArrayList<>();
        if (Files2.isMac()) {
            Path app = home().resolve("Library/Application Support");
            r.add(new Root("Prism", app.resolve("PrismLauncher/instances")));
            r.add(new Root("MultiMC", app.resolve("MultiMC/instances")));
            r.add(new Root("Modrinth App", app.resolve("com.modrinth.theseus/profiles")));
            r.add(new Root("CurseForge", home().resolve("Documents/curseforge/minecraft/Instances")));
            r.add(new Root("ATLauncher", app.resolve("ATLauncher/instances")));
        } else if (Files2.isWindows()) {
            Path a = appdata();
            r.add(new Root("Prism", a.resolve("PrismLauncher/instances")));
            r.add(new Root("Modrinth App", a.resolve("com.modrinth.theseus/profiles")));
            r.add(new Root("CurseForge", home().resolve("curseforge/minecraft/Instances")));
            r.add(new Root("ATLauncher", a.resolve("ATLauncher/instances")));
        } else {
            String x = System.getenv("XDG_DATA_HOME");
            Path share = x != null && !x.isEmpty() ? Path.of(x) : home().resolve(".local/share");
            r.add(new Root("Prism", share.resolve("PrismLauncher/instances")));
            r.add(new Root("MultiMC", home().resolve(".local/share/multimc/instances")));
            r.add(new Root("Modrinth App", share.resolve("com.modrinth.theseus/profiles")));
            r.add(new Root("CurseForge", home().resolve("curseforge/minecraft/Instances")));
            r.add(new Root("ATLauncher", share.resolve("ATLauncher/instances")));
        }
        return r;
    }

    /** NeoForge version -> its Minecraft version: 21.8.57 -> 1.21.8, 26.1.2.130 -> 26.1.2, 26.3.0.119 -> 26.3. */
    public static String mcOfNeo(String neo) {
        String[] p = (neo == null ? "" : neo).split("[.-]", -1);
        if (p.length < 3) return null;
        for (int k = 0; k < 3; k++) if (!p[k].matches("[0-9]+")) return null;
        if (Integer.parseInt(p[0]) < 26) return "1." + p[0] + (!p[1].equals("0") ? "." + p[1] : "");
        return !p[2].equals("0") ? p[0] + "." + p[1] + "." + p[2] : p[0] + "." + p[1];
    }

    static Map<String, Object> readJson(Path p) {
        try {
            return Json.map(Json.parse(Files2.readText(p)));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static String s(Object o) {
        return o == null ? null : o instanceof String ? (String) o : String.valueOf(o);
    }

    static String or(String a, String b) {
        return a != null && !a.isEmpty() ? a : b;
    }

    /** The NeoForge profiles of the official launcher in {@code mcdir}. */
    public static List<Instance> official(Path mcdir) {
        Map<String, Object> d = readJson(mcdir.resolve("launcher_profiles.json"));
        List<Instance> out = new ArrayList<>();
        if (d == null) return out;
        Map<String, Object> profs = Json.mapOrEmpty(d, "profiles");
        for (String k : new java.util.TreeSet<>(profs.keySet())) {
            Map<String, Object> p = Json.map(profs.get(k));
            if (p == null) continue;
            String vid = or(s(p.get("lastVersionId")), "");
            if (!vid.startsWith("neoforge-")) continue;
            String neo = vid.substring("neoforge-".length());
            Map<String, Object> vj = readJson(mcdir.resolve("versions").resolve(vid).resolve(vid + ".json"));
            String mc = or(vj == null ? null : s(vj.get("inheritsFrom")), mcOfNeo(neo));
            String gd = s(p.get("gameDir"));
            out.add(new Instance("Minecraft Launcher", or(s(p.get("name")), k), gd != null && !gd.isEmpty() ? Path.of(gd) : mcdir,
                    mc, neo, k));
        }
        return out;
    }

    static final Pattern CFG_NAME = Pattern.compile("(?m)^name=(.+)$");

    public static Instance prism(Path inst, String launcher) {
        Map<String, Object> pack = readJson(inst.resolve("mmc-pack.json"));
        if (pack == null || pack.isEmpty()) return null;
        String mc = null, neo = null;
        List<Object> comps = Json.list(pack.get("components"));
        for (Object co : comps == null ? List.of() : comps) {
            Map<String, Object> c = Json.map(co);
            if (c == null) continue;
            if ("net.minecraft".equals(c.get("uid"))) mc = s(c.get("version"));
            else if ("net.neoforged".equals(c.get("uid"))) neo = s(c.get("version"));
        }
        if (neo == null || neo.isEmpty()) return null;
        Path game = inst.resolve(".minecraft");
        if (!Files.isDirectory(game) && Files.isDirectory(inst.resolve("minecraft"))) game = inst.resolve("minecraft");
        String name = inst.getFileName().toString();
        try {
            Matcher m = CFG_NAME.matcher(Files2.readText(inst.resolve("instance.cfg")));
            if (m.find()) name = m.group(1).strip();
        } catch (IOException e) {
            // no instance.cfg: the folder's name
        }
        return new Instance(launcher, name, game, or(mc, mcOfNeo(neo)), neo, null);
    }

    public static Instance curseforge(Path inst) {
        Map<String, Object> d = readJson(inst.resolve("minecraftinstance.json"));
        if (d == null || d.isEmpty()) return null;
        String loader = or(s(Json.mapOrEmpty(d, "baseModLoader").get("name")), "");
        if (!loader.startsWith("neoforge-")) return null;
        String neo = loader.substring("neoforge-".length());
        return new Instance("CurseForge", or(s(d.get("name")), inst.getFileName().toString()), inst,
                or(s(d.get("gameVersion")), mcOfNeo(neo)), neo, null);
    }

    public static Instance modrinthJson(Path prof) {
        Map<String, Object> d = readJson(prof.resolve("profile.json"));
        if (d == null || d.isEmpty()) return null;
        Map<String, Object> meta = d.containsKey("metadata") ? Json.mapOrEmpty(d, "metadata") : d;
        if (!"neoforge".equals(or(s(meta.get("loader")), "").toLowerCase(Locale.ROOT))) return null;
        Object nv = meta.get("loader_version");
        String neo = nv instanceof Map ? s(Json.map(nv).get("id")) : s(nv);
        return new Instance("Modrinth App", or(s(meta.get("name")), prof.getFileName().toString()), prof,
                or(s(meta.get("game_version")), mcOfNeo(neo)), neo, null);
    }

    /** The Modrinth App's own list (app.db), read with this installer's SQLite reader, never written. */
    public static List<Instance> modrinthDb(Path appDir) {
        Path db = appDir.resolve("app.db");
        List<Instance> out = new ArrayList<>();
        if (!Files.isRegularFile(db)) return out;
        List<Map<String, Object>> rows;
        try {
            rows = Sqlite.rows(db, "profiles");
        } catch (IOException | RuntimeException e) {
            return out;
        }
        rows.sort((a, b) -> String.valueOf(a.get("path")).compareTo(String.valueOf(b.get("path"))));
        for (Map<String, Object> r : rows) {
            String path = s(r.get("path"));
            if ("neoforge".equals(String.valueOf(r.get("mod_loader")).toLowerCase(Locale.ROOT)) && path != null && !path.isEmpty()) {
                String neo = s(r.get("mod_loader_version"));
                out.add(new Instance("Modrinth App", or(s(r.get("name")), path), appDir.resolve("profiles").resolve(path),
                        or(s(r.get("game_version")), mcOfNeo(neo)), neo, null));
            }
        }
        return out;
    }

    /** Every NeoForge instance found; {@code roots} null means this system's launcher folders. */
    public static List<Instance> discover(Path mcdir, List<Root> roots) {
        Path mc = mcdir != null ? mcdir : officialDefault();
        List<Instance> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        java.util.function.Consumer<Instance> add = i -> {
            if (i == null || i.neoforge == null || i.neoforge.isEmpty()) return;
            if (seen.add(Files2.sameKey(i.gameDir))) out.add(i);
        };
        official(mc).forEach(add);
        for (Root r : roots == null ? launcherRoots() : roots) {
            if (!Files.isDirectory(r.dir)) continue;
            if (r.launcher.equals("Modrinth App")) modrinthDb(r.dir.getParent()).forEach(add);
            for (Path inst : Files2.children(r.dir)) {
                if (!Files.isDirectory(inst)) continue;
                switch (r.launcher) {
                    case "Prism": case "MultiMC": add.accept(prism(inst, r.launcher)); break;
                    case "Modrinth App": add.accept(modrinthJson(inst)); break;
                    case "CurseForge": add.accept(curseforge(inst)); break;
                    default: break;
                }
            }
        }
        return out;
    }

    /** --instance FOLDER: the instance it is (its game folder, or for Prism/MultiMC the instance folder), or null. */
    public static Instance identify(Path folder, Path mcdir, List<Root> roots) {
        if (!Files.isDirectory(folder)) return null;
        for (Path cand : new Path[]{folder, folder.toAbsolutePath().getParent()}) {
            if (cand == null) continue;
            Instance i = prism(cand, "Prism");
            if (i != null && (cand.equals(folder) || Files2.samePath(i.gameDir, folder))) return i;
        }
        Instance i = curseforge(folder);
        if (i == null) i = modrinthJson(folder);
        if (i != null) return i;
        Path parent = folder.toAbsolutePath().getParent();
        if (parent != null && parent.getFileName() != null && parent.getFileName().toString().equals("profiles"))
            for (Instance x : modrinthDb(parent.getParent()))
                if (Files2.samePath(x.gameDir, folder)) return x;
        for (Instance x : discover(mcdir, roots))
            if (Files2.samePath(x.gameDir, folder)) return x;
        return null;
    }
}
