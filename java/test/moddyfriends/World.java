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
            String[][] mods = {{"e4all", "e4all"}, {"voicechat", "voicechat"}, {"automodpack", "automodpack"}};
            for (int i = 0; i < mods.length; i++) {
                String name = mods[i][0] + "-" + mc + ".jar";
                byte[] data = jar(mods[i][1], "# " + mc);
                String url = mrUrl(i, name);
                blobs.put(url, data);
                vm.put(mods[i][0], Json.obj("channel", mods[i][0].equals("automodpack") ? "beta" : "release", "version_id", ("V" + i).repeat(4), "version_number", "1.0",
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
        Map<String, Object> mods = Json.obj("e4all", Json.obj("name", "e4all", "modrinth", "e4all"),
                "voicechat", Json.obj("name", "Simple Voice Chat", "modrinth", "simple-voice-chat"),
                "automodpack", Json.obj("name", "AutoModpack", "modrinth", "automodpack", "version", "5.0.0-rc.7", "why", "F17"),
                "moddyfriends", Json.obj("name", "Moddy Friends", "github", Bundle.FRIENDS_REPO, "enabled", false, "why", "F16"));
        bundle = Json.obj("schema", 1L, "id", "2026-12-02.1", "repositories",
                Json.obj("moddy", Bundle.TRUSTED_REPOS.get(0), "worlds", Bundle.TRUSTED_REPOS.get(1)), "mods", mods,
                "versions", versions, "unsupported", Json.obj("1.21.9", "no AutoModpack 5.0.0-rc.7 build for NeoForge",
                        "1.21.3", "no e4all build for NeoForge; no AutoModpack 5.0.0-rc.7 build for NeoForge"));
        Bundle.validate(bundle);
        bundleDir = tmp.resolve("bundles");
        Files.createDirectories(bundleDir);
        writeBundle();
    }

    public void writeBundle() throws IOException {
        Files.writeString(bundleDir.resolve(bundle.get("id") + ".json"), Bundle.dumps(bundle), StandardCharsets.UTF_8);
    }

    /** The jar the interim bundle pins (tests/helpers.py's make_interim), once {@link #makeInterim} has run. */
    public byte[] friendsJar;

    /**
     * The fixture bundle as an interim one (F21, tests/helpers.py's make_interim): Moddy Friends enabled, pinned to this
     * repository's release moddyfriends-0.1.0-mc1.21.8 (a pre-release), for 1.21.8 only; 1.21.1 and 26.3 unsupported.
     */
    public Map<String, Object> makeInterim(boolean prerelease) throws IOException {
        byte[] data = jar("moddyfriends", "# 0.1.0");
        String tag = "moddyfriends-0.1.0-mc1.21.8", name = "moddyfriends-0.1.0+mc1.21.8.jar";
        String url = "https://github.com/" + Bundle.FRIENDS_REPO + "/releases/download/" + tag + "/moddyfriends-0.1.0%2Bmc1.21.8.jar";
        blobs.put(url, data);
        friendsJar = data;
        Json.map(bundle.get("mods")).put("moddyfriends", Json.obj("name", "Moddy Friends", "github", Bundle.FRIENDS_REPO, "why", "F16, F21"));
        Map<String, Object> versions = Json.map(bundle.get("versions"));
        Json.map(Json.map(versions.get("1.21.8")).get("mods")).put("moddyfriends", Json.obj("tag", tag, "version_number", "0.1.0",
                "filename", name, "url", url, "size", (long) data.length, "sha512", Files2.hash(data, "sha512"), "prerelease", prerelease));
        for (String mc : List.of("1.21.1", "26.3")) {
            versions.remove(mc);
            Json.map(bundle.get("unsupported")).put(mc, "Moddy Friends is not released for this version yet");
        }
        bundle.put("interim", "Moddy Friends 0.1.0 for 1.21.8 is a pre-release (F21)");
        Bundle.validate(bundle);
        writeBundle();
        return bundle;
    }

    /**
     * The fixture bundle with Just Moddy recorded apart (#22, tests/helpers.py's make_solo): {@code solo} for every
     * version with a full Moddy release, 26.3 (also after makeInterim) and 1.21.10, which only Just Moddy offers.
     */
    public Map<String, Object> makeSolo() throws IOException {
        Map<String, Object> solo = new LinkedHashMap<>(), versions = Json.map(bundle.get("versions"));
        for (Map.Entry<String, Object> e : versions.entrySet()) {
            Map<String, Object> v = Json.map(e.getValue());
            Object rel = Json.mapOrEmpty(v, "moddy").get("release");
            if (Json.truthy(rel)) solo.put(e.getKey(), Json.obj("neoforge", v.get("neoforge"), "neoforge_from", "test", "moddy", rel));
        }
        if (!solo.containsKey("26.3"))
            solo.put("26.3", Json.obj("neoforge", "26.3.0.117", "neoforge_from", "test",
                    "moddy", gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", "1.0.9", "26.3")));
        solo.put("1.21.10", Json.obj("neoforge", "21.10.64", "neoforge_from", "test",
                "moddy", gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", "1.0.9", "1.21.10")));
        bundle.put("solo", solo);
        Json.map(bundle.get("unsupported")).put("1.21.10", "Moddy Friends is not released for this version yet");
        Bundle.validate(bundle);
        writeBundle();
        return bundle;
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
