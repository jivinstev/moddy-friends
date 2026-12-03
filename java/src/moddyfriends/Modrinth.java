package moddyfriends;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keep your mods (F12, docs/DECISIONS.md): the host's other mods go to friends through Modrinth, never through us; the
 * same rules and words as moddy_friends/modrinth.py.
 *
 * <p>The host: {@link #snapshot} hashes every other enabled jar in the instance's mods/ (a disabled one ends
 * {@code .disabled}) and looks them all up in one {@code POST /v2/version_files} (sha512), then reads the projects'
 * {@code client_side} in one {@code GET /v2/projects}. The guest: {@link #resolve} turns the invitation's ids back into
 * files in one {@code GET /v2/versions}: each version's primary file, when it is for NeoForge and the invitation's
 * Minecraft, from cdn.modrinth.com, checked against Modrinth's sha512. One mod never stops a join; a required dependency
 * that is not listed is reported, never added. Nothing is uploaded anywhere.
 */
public final class Modrinth {
    public static final String LOADER = "neoforge";
    public static final String KEY = "mod-";
    public static final String NOT_FOUND = "not-found", NOT_FOR = "not-for", TOO_MANY = "too-many";
    static final Pattern LOCAL_NAME = Pattern.compile("[A-Za-z0-9._+-]+\\.jar");
    static final Pattern PROJECT = Pattern.compile("https://cdn\\.modrinth\\.com/data/([A-Za-z0-9]{8})/versions/.*");
    static final Pattern DISPLAY = Pattern.compile("(?m)^\\s*displayName\\s*=\\s*\"([^\"$]+)\"");
    public static final Comparator<String> BY_NAME = Comparator.comparing((String t) -> t.toLowerCase(Locale.ROOT))
            .thenComparing(Comparator.naturalOrder());

    private Modrinth() {}

    /** One of the host's mods that friends get: its version, project, title and the host's file. */
    public static final class Shared {
        public final String id, project, file;
        public String title;
        /** "listed for 1.21.6" when Modrinth's listing does not name this Minecraft (shared all the same), else null. */
        public String note;
        /** Its required dependencies: {project id or null, version id or null}. */
        final List<String[]> deps = new ArrayList<>();

        Shared(String id, String project, String title, String file) {
            this.id = id;
            this.project = project;
            this.title = title;
            this.file = file;
        }
    }

    /** One the friends add themselves, and why ({@link #NOT_FOUND}, {@link #NOT_FOR}, {@link #TOO_MANY}). */
    public static final class Unshared {
        public final String label, why;

        Unshared(String label, String why) {
            this.label = label;
            this.why = why;
        }
    }

    /** The host's snapshot. {@code error} non-null: Modrinth could not be asked, and nothing is shared. */
    public static final class Snapshot {
        public final List<Shared> shared = new ArrayList<>();
        public final List<Unshared> unshared = new ArrayList<>();
        public final List<String> serverOnly = new ArrayList<>();
        /** A shared mod's required dependency that is neither shared nor in the bundle: {mod, needs}. */
        public final List<String[]> deps = new ArrayList<>();
        public String error;

        public List<String> ids() {
            List<String> out = new ArrayList<>();
            for (Shared s : shared) out.add(s.id);
            return out;
        }

        public List<String> sharedTitles() {
            List<Shared> l = new ArrayList<>(shared);
            l.sort(Comparator.comparing((Shared s) -> s.title, BY_NAME));
            List<String> t = new ArrayList<>();
            for (Shared s : l) t.add(withNote(s.title, s.note));
            return t;
        }

        /** {id: note} for the shared mods Modrinth lists for other Minecraft versions only. */
        public Map<String, Object> notes() {
            Map<String, Object> m = new TreeMap<>();
            for (Shared s : shared) if (s.note != null) m.put(s.id, s.note);
            return m;
        }

        public List<String> labels(String why) {
            List<String> out = new ArrayList<>();
            for (Unshared u : unshared) if (u.why.equals(why)) out.add(u.label);
            return out;
        }
    }

    /** The Modrinth project id in a cdn.modrinth.com URL, or null. */
    public static String projectOf(String url) {
        Matcher m = PROJECT.matcher(url == null ? "" : url);
        return m.matches() ? m.group(1) : null;
    }

    /** The Modrinth projects of the bundle's own mods for Minecraft {@code mc}. */
    public static Set<String> bundleProjects(Map<String, Object> b, String mc) {
        Set<String> out = new TreeSet<>();
        Map<String, Object> v = Json.mapOrEmpty(Json.mapOrEmpty(b, "versions"), mc);
        for (Object pin : Json.mapOrEmpty(v, "mods").values()) {
            Map<String, Object> p = Json.map(pin);
            String pid = p == null ? null : projectOf(Json.str(p.get("url")));
            if (pid != null) out.add(pid);
        }
        return out;
    }

    /** The first mod's displayName in a jar's neoforge.mods.toml, or null. */
    public static String displayName(byte[] data) {
        try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(data))) {
            for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (!e.getName().equals("META-INF/neoforge.mods.toml")) continue;
                byte[] t = z.readNBytes(4 << 20);
                Matcher m = DISPLAY.matcher(new String(t, StandardCharsets.UTF_8));
                return m.find() ? m.group(1).strip() : null;
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /** A jar in the host's mods/ that is not ours. */
    static final class Jar {
        final String file, sha512, label;

        Jar(String file, String sha512, String label) {
            this.file = file;
            this.sha512 = sha512;
            this.label = label;
        }
    }

    /** Every enabled jar in {@code modsDir} not named in {@code excludeNames} and declaring none of {@code excludeModids}. */
    static List<Jar> otherJars(Path modsDir, Collection<String> excludeNames, Collection<String> excludeModids) {
        List<Jar> out = new ArrayList<>();
        for (Path p : Files2.children(modsDir)) {
            String n = p.getFileName().toString();
            if (!Files.isRegularFile(p) || !n.toLowerCase(Locale.ROOT).endsWith(".jar") || excludeNames.contains(n)) continue;
            byte[] data;
            try {
                data = Files.readAllBytes(p);
            } catch (IOException e) {
                continue;
            }
            List<String> ids;
            try {
                ids = Files2.jarModids(data);
            } catch (IOException | RuntimeException e) {
                ids = List.of();
            }
            if (ids.stream().anyMatch(excludeModids::contains)) continue;
            String label = displayName(data);
            out.add(new Jar(n, Files2.hash(data, "sha512"), label == null || label.isEmpty() ? n : label));
        }
        return out;
    }

    static boolean versionOk(Object o) {
        Map<String, Object> v = Json.map(o);
        return v != null && v.get("id") instanceof String && Invite.MOD_ID_RE.matcher((String) v.get("id")).matches()
                && v.get("project_id") instanceof String && Invite.MOD_ID_RE.matcher((String) v.get("project_id")).matches()
                && Json.list(v.get("files")) != null;
    }

    /**
     * A Modrinth version is for NeoForge. Its game_versions do not decide whether it is shared (F12): the host runs that
     * exact file on this Minecraft, and the friend gets the identical file, checked by hash.
     */
    public static boolean neoforge(Map<String, Object> v) {
        List<Object> l = Json.list(v.get("loaders"));
        return l != null && l.contains(LOADER);
    }

    /** Null when Modrinth lists {@code v} for Minecraft {@code mc}; else what it is listed for ("listed for 1.21.6"). */
    public static String listedNote(Map<String, Object> v, String mc) {
        List<Object> gv = Json.list(v.get("game_versions"));
        if (gv != null && gv.contains(mc)) return null;
        TreeSet<String> nums = new TreeSet<>(Invite.MC_ORDER);
        for (Object g : gv == null ? List.of() : gv) if (g instanceof String && Invite.MC_RE.matcher((String) g).matches()) nums.add((String) g);
        if (nums.isEmpty()) return "listed for other Minecraft versions";
        List<String> l = new ArrayList<>(nums);
        String last = String.join(", ", l.subList(Math.max(0, l.size() - 3), l.size()));
        return "listed for " + last + (l.size() > 3 ? " and older" : "");
    }

    public static String withNote(String title, String note) {
        return note == null ? title : title + " (" + note + ")";
    }

    /** A version's primary file (or its only file), or null. */
    public static Map<String, Object> primaryFile(Map<String, Object> v) {
        List<Map<String, Object>> files = new ArrayList<>();
        for (Object f : Json.list(v.get("files"))) if (Json.map(f) != null) files.add(Json.map(f));
        for (Map<String, Object> f : files) if (Boolean.TRUE.equals(f.get("primary"))) return f;
        return files.size() == 1 ? files.get(0) : null;
    }

    static String sha512Of(Map<String, Object> f) {
        return f == null ? null : Json.str(Json.mapOrEmpty(f, "hashes").get("sha512"));
    }

    /** A Modrinth {@code ids} query value: a compact JSON array, URL-encoded. */
    public static String idsParam(Collection<String> ids) {
        return URLEncoder.encode(Json.compact(new ArrayList<Object>(ids)), StandardCharsets.UTF_8);
    }

    static String why(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    /** The host's other mods, looked up on Modrinth; network trouble is {@code error}, never an exception. */
    public static Snapshot snapshot(Path modsDir, Net net, String mc, Collection<String> excludeNames,
                                    Collection<String> excludeModids, Collection<String> excludeProjects) {
        Snapshot res = new Snapshot();
        List<Jar> jars = otherJars(modsDir, excludeNames, excludeModids);
        if (jars.isEmpty()) return res;
        Map<String, Shared> cands = new TreeMap<>();
        Map<String, Object> projects = new LinkedHashMap<>();
        List<Unshared> unshared = new ArrayList<>();
        try {
            Set<String> hashes = new TreeSet<>();
            for (Jar j : jars) hashes.add(j.sha512);
            Map<String, Object> found = Json.map(net.modrinth("version_files",
                    Json.obj("hashes", new ArrayList<Object>(hashes), "algorithm", "sha512")));
            if (found == null) throw new IOException("Modrinth's answer is not what its API documents");
            for (Jar j : jars) {
                Object vo = found.get(j.sha512);
                if (!versionOk(vo)) {
                    unshared.add(new Unshared(j.label, NOT_FOUND));
                    continue;
                }
                Map<String, Object> v = Json.map(vo);
                String pid = (String) v.get("project_id"), vid = (String) v.get("id");
                if (excludeProjects.contains(pid)) continue;
                Map<String, Object> f = primaryFile(v);
                if (!neoforge(v) || f == null || !j.sha512.equals(sha512Of(f))) {
                    unshared.add(new Unshared(j.label, NOT_FOR));
                    continue;
                }
                if (!cands.containsKey(vid)) {
                    Shared sh = new Shared(vid, pid, j.label, j.file);
                    sh.deps.addAll(required(v));
                    sh.note = listedNote(v, mc);
                    cands.put(vid, sh);
                }
            }
            if (!cands.isEmpty()) {
                Set<String> pids = new TreeSet<>();
                for (Shared c : cands.values()) {
                    pids.add(c.project);
                    for (String[] d : c.deps) if (d[0] != null) pids.add(d[0]);
                }
                List<Object> got = Json.list(net.modrinth("projects?ids=" + idsParam(pids), null));
                if (got == null) throw new IOException("Modrinth's answer is not what its API documents");
                for (Object po : got) {
                    Map<String, Object> p = Json.map(po);
                    if (p != null && p.get("id") instanceof String) projects.put((String) p.get("id"), p);
                }
            }
        } catch (IOException e) {
            res.error = why(e);
            return res;
        }
        List<Shared> shared = new ArrayList<>();
        for (Shared c : cands.values()) {
            Map<String, Object> p = Json.map(projects.get(c.project));
            if (p == null) p = Json.obj();
            String t = Json.str(p.get("title"));
            if (t != null && !t.strip().isEmpty()) c.title = t.strip();
            if ("unsupported".equals(p.get("client_side"))) {
                res.serverOnly.add(c.title);
                continue;
            }
            shared.add(c);
        }
        res.shared.addAll(shared.subList(0, Math.min(shared.size(), Invite.MAX_MODS)));
        for (Shared c : shared.subList(Math.min(shared.size(), Invite.MAX_MODS), shared.size()))
            unshared.add(new Unshared(c.title, TOO_MANY));
        unshared.sort(Comparator.comparing((Unshared u) -> u.why).thenComparing(u -> u.label, BY_NAME));
        res.unshared.addAll(unshared);
        res.serverOnly.sort(BY_NAME);
        Set<String> have = new HashSet<>(excludeProjects), ids = new HashSet<>();
        for (Shared c : res.shared) {
            have.add(c.project);
            ids.add(c.id);
        }
        for (Shared c : res.shared)
            for (String[] d : c.deps) {
                if ((d[0] != null && have.contains(d[0])) || (d[1] != null && ids.contains(d[1]))) continue;
                Map<String, Object> p = Json.map(projects.get(d[0]));
                String t = p == null ? null : Json.str(p.get("title"));
                String need = t != null && !t.strip().isEmpty() ? t.strip() : d[0] != null ? d[0] : d[1];
                boolean seen = false;
                for (String[] x : res.deps) seen |= x[0].equals(c.title) && x[1].equals(need);
                if (!seen) res.deps.add(new String[]{c.title, need});
            }
        res.deps.sort(Comparator.comparing((String[] x) -> x[0], BY_NAME).thenComparing(x -> x[1], BY_NAME));
        return res;
    }

    /** A version's required dependencies, as {project id or null, version id or null}. */
    static List<String[]> required(Map<String, Object> v) {
        List<String[]> out = new ArrayList<>();
        List<Object> deps = Json.list(v.get("dependencies"));
        for (Object o : deps == null ? List.of() : deps) {
            Map<String, Object> d = Json.map(o);
            if (d == null || !"required".equals(d.get("dependency_type"))) continue;
            String pid = Json.str(d.get("project_id")), dv = Json.str(d.get("version_id"));
            if (pid != null && !Invite.MOD_ID_RE.matcher(pid).matches()) pid = null;
            if (dv != null && !Invite.MOD_ID_RE.matcher(dv).matches()) dv = null;
            if (pid != null || dv != null) out.add(new String[]{pid, dv});
        }
        return out;
    }

    /** What the host is told about their other mods (moddy_friends/modrinth.py's host_lines). */
    public static List<String> hostLines(Snapshot res, String mc) {
        List<String> out = new ArrayList<>();
        if (res.error != null) {
            out.add("NOTE: Modrinth could not be reached (" + res.error + "), so this invitation has only the shared set, "
                    + "not your other mods. Run host again later to add them.");
            return out;
        }
        int n = res.shared.size();
        if (n > 0) {
            out.add("Your friends get your " + n + " other mod" + (n != 1 ? "s" : "") + " too (from Modrinth):");
            for (String t : res.sharedTitles()) out.add("  + " + t);
        }
        for (String[] d : res.deps)
            out.add("NOTE: " + d[0] + " needs " + d[1] + ", which is not in your link: your friends need to add it "
                    + "themselves (or add it to your game and run host again).");
        if (!res.serverOnly.isEmpty()) out.add("Not shared, server-only on Modrinth: " + String.join(", ", res.serverOnly) + ".");
        String[][] groups = {{NOT_FOUND, "aren't on Modrinth"},
                {NOT_FOR, "are on Modrinth, but not as a NeoForge download"},
                {TOO_MANY, "are more than the " + Invite.MAX_MODS + " an invitation can carry"}};
        for (String[] g : groups) {
            List<String> labels = res.labels(g[0]);
            if (labels.isEmpty()) continue;
            int k = labels.size();
            String words = k != 1 ? g[1] : g[1].replace("aren't", "isn't").replaceFirst("are ", "is ");
            out.add((k != 1 ? "These" : "This") + " " + k + " mod" + (k != 1 ? "s" : "") + " " + words
                    + ", so your friends need to add " + (k != 1 ? "them" : "it") + " themselves:");
            for (String l : labels) out.add("  - " + l);
        }
        return out;
    }

    /** The file name a shared mod gets in mods/: Modrinth's, with anything but letters, digits and . _ + - made {@code _}. */
    public static String localName(Object filename) {
        if (!(filename instanceof String)) return null;
        String n = ((String) filename).replaceAll("[^A-Za-z0-9._+-]", "_");
        return LOCAL_NAME.matcher(n).matches() && !n.equalsIgnoreCase(".jar") ? n : null;
    }

    /** The guest's other mods: their files, and the lines a player is told. */
    public static final class Resolved {
        public final List<Core.Spec> specs = new ArrayList<>();
        public final List<String> skipped = new ArrayList<>(), deps = new ArrayList<>();
        public String error;
    }

    /**
     * The invitation's mod ids -> files to install. {@code taken}: file names the bundle's files use. {@code prev}: the
     * install's earlier state: a listed mod Modrinth cannot give now (gone, or no answer) keeps the copy installed earlier.
     */
    public static Resolved resolve(List<String> ids, Net net, String mc, Map<String, Object> b, Collection<String> taken,
                                   Map<String, Object> prev, String host) {
        Resolved res = new Resolved();
        if (ids.isEmpty()) return res;
        Map<String, Map<String, Object>> before = new LinkedHashMap<>();
        List<Object> pf = prev == null ? null : Json.list(prev.get("files"));
        for (Object fo : pf == null ? List.of() : pf) {
            Map<String, Object> f = Json.map(fo);
            String k = Json.str(f.get("key"));
            if (k != null && k.startsWith(KEY)) before.put(k, f);
        }
        List<Object> got = null;
        try {
            got = Json.list(net.modrinth("versions?ids=" + idsParam(ids), null));
            if (got == null) throw new IOException("Modrinth's answer is not what its API documents");
        } catch (IOException e) {
            res.error = why(e);
            got = null;
        }
        Map<String, Map<String, Object>> by = new TreeMap<>();
        for (Object vo : got == null ? List.of() : got) if (versionOk(vo)) by.put((String) Json.map(vo).get("id"), Json.map(vo));
        Set<String> ours = bundleProjects(b, mc), listed = new HashSet<>();
        for (Map<String, Object> v : by.values()) listed.add((String) v.get("project_id"));
        Set<String> names = new HashSet<>(taken);
        Map<String, String> titles = new LinkedHashMap<>();
        if (!by.isEmpty()) {
            Set<String> want = new TreeSet<>(listed);
            want.addAll(depProjects(by.values()));
            titles = titles(net, want);
        }
        for (String vid : ids) {
            Map<String, Object> v = by.get(vid);
            if (v == null) {
                Map<String, Object> old = before.get(KEY + vid);
                if (old != null) {
                    String algo = Json.truthy(old.get("sha512")) ? "sha512" : "sha256";
                    Core.Spec s = new Core.Spec(KEY + vid, (String) old.get("name"), (String) old.get("url"),
                            Json.integer(old.get("size")), algo, (String) old.get(algo), null);
                    s.title = (String) old.get("name");
                    s.optional = true;
                    res.specs.add(s);
                    names.add(s.name);
                    if (got != null) res.skipped.add(old.get("name") + ": Modrinth no longer has it; the copy installed earlier is kept");
                } else if (got != null) res.skipped.add("mod " + vid + ": Modrinth no longer has it, so it is skipped");
                continue;
            }
            String pid = (String) v.get("project_id");
            String title = titles.containsKey(pid) ? titles.get(pid) : Json.truthy(v.get("name")) ? String.valueOf(v.get("name")) : vid;
            Map<String, Object> f = primaryFile(v);
            if (ours.contains(pid)) {
                res.skipped.add(title + ": it is one of the shared set's own mods, so the bundle's copy is used");
                continue;
            }
            if (!neoforge(v)) {
                res.skipped.add(title + ": Modrinth does not list this version for NeoForge, so it is skipped");
                continue;
            }
            String url = f == null ? null : Json.str(f.get("url")), sha512 = sha512Of(f);
            String name = f == null ? null : localName(f.get("filename"));
            Long size = f == null ? null : Json.integer(f.get("size"));
            if (f == null || url == null || !Bundle.MODRINTH_URL.matcher(url).matches()
                    || !url.contains("/data/" + pid + "/versions/" + vid + "/") || sha512 == null
                    || !Bundle.SHA512.matcher(sha512).matches() || size == null || size <= 0 || name == null) {
                res.skipped.add(title + ": Modrinth gives no download this installer can check, so it is skipped");
                continue;
            }
            if (names.contains(name)) {
                res.skipped.add(title + ": another file is already named " + name + ", so it is skipped");
                continue;
            }
            names.add(name);
            Core.Spec s = new Core.Spec(KEY + vid, name, url, size, "sha512", sha512, null);
            s.title = title;
            s.optional = true;
            s.note = listedNote(v, mc);
            res.specs.add(s);
        }
        if (res.error != null) {
            int n = ids.size();
            res.skipped.add(0, "Modrinth could not be reached (" + res.error + "): " + host + "'s " + n + " other mod"
                    + (n != 1 ? "s" : "") + " could not be checked; any installed before are kept. Run join again later.");
        }
        Set<String> have = new HashSet<>(listed);
        have.addAll(ours);
        for (Map<String, Object> v : by.values()) {
            if (!ids.contains(v.get("id"))) continue;
            List<Object> deps = Json.list(v.get("dependencies"));
            for (Object dobj : deps == null ? List.of() : deps) {
                Map<String, Object> d = Json.map(dobj);
                if (d == null || !"required".equals(d.get("dependency_type"))) continue;
                String dp = Json.str(d.get("project_id")), dv = Json.str(d.get("version_id"));
                if ((dp != null && !dp.isEmpty() && have.contains(dp)) || (dv != null && !dv.isEmpty() && ids.contains(dv))) continue;
                String need = titles.get(dp);
                if (need == null) need = dp != null && !dp.isEmpty() ? dp : dv != null && !dv.isEmpty() ? dv : "a mod";
                String who = titles.get(v.get("project_id"));
                if (who == null) who = Json.truthy(v.get("name")) ? String.valueOf(v.get("name")) : (String) v.get("id");
                String line = who + " needs " + need + ", which is not in " + host + "'s list: it is not added automatically (ask "
                        + host + ", or add it yourself)";
                if (!res.deps.contains(line)) res.deps.add(line);
            }
        }
        return res;
    }

    static Set<String> depProjects(Collection<Map<String, Object>> versions) {
        Set<String> out = new TreeSet<>();
        for (Map<String, Object> v : versions) {
            List<Object> deps = Json.list(v.get("dependencies"));
            for (Object dobj : deps == null ? List.of() : deps) {
                Map<String, Object> d = Json.map(dobj);
                if (d != null && "required".equals(d.get("dependency_type")) && d.get("project_id") instanceof String
                        && Invite.MOD_ID_RE.matcher((String) d.get("project_id")).matches())
                    out.add((String) d.get("project_id"));
            }
        }
        return out;
    }

    /** {project id: title}, in one call; empty when Modrinth does not answer. */
    static Map<String, String> titles(Net net, Collection<String> projects) {
        Map<String, String> out = new LinkedHashMap<>();
        if (projects.isEmpty()) return out;
        List<Object> got;
        try {
            got = Json.list(net.modrinth("projects?ids=" + idsParam(projects), null));
        } catch (IOException e) {
            return out;
        }
        for (Object po : got == null ? List.of() : got) {
            Map<String, Object> p = Json.map(po);
            if (p != null && p.get("id") instanceof String && p.get("title") instanceof String && !((String) p.get("title")).strip().isEmpty())
                out.put((String) p.get("id"), ((String) p.get("title")).strip());
        }
        return out;
    }
}
