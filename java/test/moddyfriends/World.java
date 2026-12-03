package moddyfriends;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The tests' fake universe, the Java twin of tests/helpers.py's World: jars at URLs, a bundle pinning them (2026-12-02.1,
 * covering 1.21.1, 1.21.8 and 26.3), Mojang's name lookup. It is also a {@link Net}.
 */
public final class World implements Net {
    public static final String UUID = "0123456789abcdef0123456789abcdef";
    public final Map<String, byte[]> blobs = new LinkedHashMap<>();
    public final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    public final Map<String, Map<String, Object>> accounts = new LinkedHashMap<>();
    public boolean mojangDown;
    public final Map<String, Map<String, Object>> mrVersions = new LinkedHashMap<>(), mrProjects = new LinkedHashMap<>();
    public boolean modrinthDown;
    public final List<Object> releases = new ArrayList<>();
    public final Map<String, Object> bundle;
    public final Path bundleDir;

    public static byte[] jar(String modid, String extra) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(b)) {
                ZipEntry e = new ZipEntry("META-INF/neoforge.mods.toml");
                e.setTime(318211200000L);
                z.putNextEntry(e);
                z.write(("modLoader=\"javafml\"\n[[mods]]\nmodId=\"" + modid + "\"\nversion=\"1\"\n" + extra).getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
            return b.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String mrUrl(int n, String name) {
        return "https://cdn.modrinth.com/data/PROJ000" + n + "/versions/VERS000" + n + "/" + name;
    }

    public World(Path tmp) throws IOException {
        accounts.put("exampleplayer", Json.obj("id", UUID, "name", "ExamplePlayer"));
        Map<String, Object> versions = new LinkedHashMap<>();
        Object[][] rows = {{"1.21.1", "21.1.268", null, null}, {"1.21.8", "21.8.57", "1.0.9", "1.0.16"}, {"26.3", "26.3.0.117", "1.0.9", null}};
        for (Object[] r : rows) {
            String mc = (String) r[0];
            Map<String, Object> vm = new LinkedHashMap<>();
            String[][] mods = {{"essential", "essential"}, {"voicechat", "voicechat"}};
            for (int i = 0; i < mods.length; i++) {
                String name = mods[i][0] + "-" + mc + ".jar";
                byte[] data = jar(mods[i][1], "# " + mc);
                String url = mrUrl(i, name);
                blobs.put(url, data);
                vm.put(mods[i][0], Json.obj("channel", "release", "version_id", ("V" + i).repeat(4), "version_number", "1.0",
                        "filename", name, "size", (long) data.length, "sha512", Files2.hash(data, "sha512"), "url", url));
            }
            Object md = null;
            if (r[2] != null)
                md = Json.obj("release", gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", (String) r[2], mc),
                        "prerelease", r[3] != null ? gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", (String) r[3], mc) : null,
                        "unknown", null);
            Object wd = null;
            if (mc.equals("1.21.8"))
                wd = Json.obj("isle", Json.obj("release", gh("jivinstev/Moddy-Worlds", "isle", "0.1.7", mc), "prerelease", null, "unknown", null),
                        "arena", Json.obj("release", null, "prerelease", null, "unknown", null));
            versions.put(mc, Json.obj("neoforge", r[1], "neoforge_from", "test", "mods", vm, "moddy", md, "worlds", wd));
        }
        Map<String, Object> mods = Json.obj("essential", Json.obj("name", "Essential", "modrinth", "essential"),
                "voicechat", Json.obj("name", "Simple Voice Chat", "modrinth", "simple-voice-chat"),
                "automodpack", Json.obj("name", "AutoModpack", "modrinth", "automodpack", "enabled", false, "why", "F3"));
        bundle = Json.obj("schema", 1L, "id", "2026-12-02.1", "repositories",
                Json.obj("moddy", Bundle.TRUSTED_REPOS.get(0), "worlds", Bundle.TRUSTED_REPOS.get(1)), "mods", mods,
                "versions", versions, "unsupported", Json.obj("1.21.10", "no Essential build for NeoForge",
                        "1.21.3", "only an older Essential version (1.4.1.1)"));
        Bundle.validate(bundle);
        bundleDir = tmp.resolve("bundles");
        Files.createDirectories(bundleDir);
        writeBundle();
    }

    public void writeBundle() throws IOException {
        Files.writeString(bundleDir.resolve(bundle.get("id") + ".json"), Bundle.dumps(bundle), StandardCharsets.UTF_8);
    }

    Map<String, Object> gh(String repo, String series, String ver, String mc) {
        String asset = (series.equals("moddingfromamod") ? series : "moddy" + series) + "-" + ver + "+mc" + mc + ".jar";
        String tag = series + "-" + ver + "-mc" + mc;
        byte[] data = jar(series.equals("moddingfromamod") ? "moddingfromamod" : series, "# " + ver);
        String url = "https://github.com/" + repo + "/releases/download/" + tag + "/" + asset.replace("+", "%2B");
        blobs.put(url, data);
        return Json.obj("version", ver, "tag", tag, "asset", asset, "url", url, "sha256", Files2.hash(data, "sha256"),
                "size", (long) data.length, "sha256_source", "github-digest");
    }

    public Bundle.Store store() {
        return Bundle.folder(bundleDir);
    }

    @Override
    public byte[] get(String url, long max, LongConsumer progress) throws IOException {
        calls.add(url);
        byte[] b = blobs.get(url);
        if (b == null) throw new IOException("no fixture for " + url);
        if (b.length > max) throw new IOException(url + " is more than " + max + " bytes");
        return b;
    }

    /** A mod on the fake Modrinth (tests/helpers.py's add_mod): project PRJ&lt;n&gt;, version VER&lt;n&gt;. -> the jar's bytes. */
    public byte[] addMod(int n, String modid, String mc, String title, String clientSide, List<String> loaders, String display,
                         List<Object> deps, String filename) {
        String pid = String.format("PRJ%05d", n), vid = String.format("VER%05d", n);
        byte[] data = jar(modid, display != null ? "displayName=\"" + display + "\"\n" : "");
        String name = filename != null ? filename : modid + "-" + n + ".jar";
        String url = "https://cdn.modrinth.com/data/" + pid + "/versions/" + vid + "/"
                + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        blobs.put(url, data);
        mrProjects.put(pid, Json.obj("id", pid, "title", title != null ? title : Character.toUpperCase(modid.charAt(0)) + modid.substring(1),
                "client_side", clientSide));
        mrVersions.put(vid, Json.obj("id", vid, "project_id", pid, "name", modid + " 1.0", "loaders", new ArrayList<Object>(loaders),
                "game_versions", new ArrayList<Object>(List.of(mc)), "dependencies", new ArrayList<Object>(deps),
                "files", new ArrayList<Object>(List.of(Json.obj("url", url, "filename", name, "primary", true, "size", (long) data.length,
                        "hashes", Json.obj("sha512", Files2.hash(data, "sha512"), "sha1", Files2.hash(data, "sha1")))))));
        return data;
    }

    public byte[] addMod(int n, String modid) {
        return addMod(n, modid, "1.21.8", null, "required", List.of("neoforge"), null, List.of(), null);
    }

    @Override
    public Object modrinth(String path, Object body) throws IOException {
        calls.add("modrinth:" + path.split("\\?")[0]);
        if (modrinthDown) throw new IOException("api.modrinth.com unreachable");
        if (path.equals("version_files")) {
            Map<String, Object> b = Json.map(body);
            T.eq("sha512", b.get("algorithm"));
            List<Object> want = Json.list(b.get("hashes"));
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map<String, Object> v : mrVersions.values())
                for (Object f : Json.list(v.get("files"))) {
                    Object h = Json.map(Json.map(f).get("hashes")).get("sha512");
                    if (want.contains(h)) out.put((String) h, Json.copy(v));
                }
            return out;
        }
        int k = path.indexOf("?ids=");
        String base = path.substring(0, k);
        List<Object> ids = Json.list(Json.parse(java.net.URLDecoder.decode(path.substring(k + 5), StandardCharsets.UTF_8)));
        Map<String, Map<String, Object>> src = base.equals("versions") ? mrVersions : mrProjects;
        T.check(base.equals("versions") || base.equals("projects"), "a known Modrinth path: " + path);
        List<Object> out = new ArrayList<>();
        for (Object i : ids) if (src.containsKey(i)) out.add(Json.copy(src.get(i)));
        return out;
    }

    @Override
    public List<Object> githubReleases(String repo) {
        calls.add("releases:" + repo);
        return new ArrayList<>(releases);
    }

    @Override
    public Map<String, Object> mojangProfile(String name) throws IOException {
        calls.add("mojang:" + name);
        if (mojangDown) throw new IOException("unreachable");
        return accounts.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    /** An invitation code for this world's bundle, with fields replaced. */
    public String code(Object... over) {
        Map<String, Object> m = Json.obj("name", "ExamplePlayer", "uuid", UUID, "mc", "1.21.8", "neo", "21.8.57",
                "bundle", "2026-12-02.1", "moddy", "1.0.9", "worlds", List.of());
        for (int k = 0; k < over.length; k += 2) m.put((String) over[k], over[k + 1]);
        @SuppressWarnings("unchecked")
        List<String> w = (List<String>) m.get("worlds");
        @SuppressWarnings("unchecked")
        List<String> mods = (List<String>) m.getOrDefault("mods", List.of());
        return Invite.encode(new Invite.Invitation((String) m.get("name"), (String) m.get("uuid"), (String) m.get("mc"),
                (String) m.get("neo"), (String) m.get("bundle"), (String) m.get("moddy"), w, mods));
    }

    // ── instance fixtures (tests/helpers.py's) ────────────────────────────────────────────────────────────────────

    public static Path curseforge(Path root, String name, String mc, String neo) throws IOException {
        Path d = root.resolve(name);
        Files.createDirectories(d.resolve("mods"));
        Files.writeString(d.resolve("minecraftinstance.json"), Json.compact(Json.obj("name", name, "gameVersion", mc,
                "baseModLoader", Json.obj("name", "neoforge-" + neo, "minecraftVersion", mc))));
        return d;
    }

    public static Path prism(Path root, String name, String mc, String neo) throws IOException {
        Path d = root.resolve(name);
        Files.createDirectories(d.resolve(".minecraft/mods"));
        Files.writeString(d.resolve("mmc-pack.json"), Json.compact(Json.obj("components", List.of(
                Json.obj("uid", "net.minecraft", "version", mc), Json.obj("uid", "net.neoforged", "version", neo)))));
        Files.writeString(d.resolve("instance.cfg"), "InstanceType=OneSix\nname=" + name + "\n");
        return d;
    }

    public static Path modrinthJson(Path root, String name, String mc, String neo) throws IOException {
        Path d = root.resolve(name);
        Files.createDirectories(d.resolve("mods"));
        Files.writeString(d.resolve("profile.json"), Json.compact(Json.obj("metadata", Json.obj("name", name, "game_version", mc,
                "loader", "neoforge", "loader_version", Json.obj("id", neo)))));
        return d;
    }
}
