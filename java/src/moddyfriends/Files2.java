package moddyfriends;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Hashes, atomic writes, directory listings and the mod-jar reader (player-install's place() and jar_modids()). */
public final class Files2 {
    private Files2() {}

    /** "sha1", "sha256" or "sha512" -> the JDK's name. */
    static MessageDigest digest(String algo) {
        String name;
        switch (algo) {
            case "sha1": name = "SHA-1"; break;
            case "sha256": name = "SHA-256"; break;
            case "sha512": name = "SHA-512"; break;
            default: throw new IllegalArgumentException("unknown hash " + algo);
        }
        try {
            return MessageDigest.getInstance(name);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hash(byte[] data, String algo) {
        return HexFormat.of().formatHex(digest(algo).digest(data));
    }

    public static String hashFile(Path p, String algo) throws IOException {
        MessageDigest d = digest(algo);
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[1 << 20];
            for (int n; (n = in.read(buf)) > 0; ) d.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(d.digest());
    }

    /** Whether {@code p} is a file whose {@code algo} is {@code want}. */
    public static boolean fileHas(Path p, String algo, String want) {
        try {
            return Files.isRegularFile(p) && hashFile(p, algo).equals(want);
        } catch (IOException e) {
            return false;
        }
    }

    /** os.replace: a rename that replaces the target. */
    public static void replace(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The bytes into {@code dest} through {@code dest.part}, so a reader never sees half a file. */
    public static void writeAtomic(Path dest, byte[] data) throws IOException {
        Path tmp = dest.resolveSibling(dest.getFileName() + ".part");
        Files.write(tmp, data);
        replace(tmp, dest);
    }

    public static String readText(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    /** The children of {@code dir}, sorted by name (Python's sorted(iterdir())); empty when it is no directory. */
    public static List<Path> children(Path dir) {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            s.forEach(out::add);
        } catch (IOException e) {
            return out;
        }
        out.sort((a, b) -> a.toString().compareTo(b.toString()));
        return out;
    }

    /** The *.jar files in {@code dir}, sorted. */
    public static List<Path> jars(Path dir) {
        List<Path> out = new ArrayList<>();
        for (Path p : children(dir)) if (p.getFileName().toString().endsWith(".jar") && Files.isRegularFile(p)) out.add(p);
        return out;
    }

    /** os.path.normcase(os.path.realpath(p)): the key two paths share when they are the same folder. */
    public static String sameKey(Path p) {
        Path r;
        try {
            r = p.toRealPath();
        } catch (IOException e) {
            r = p.toAbsolutePath().normalize();
        }
        String s = r.toString();
        return isWindows() ? s.toLowerCase(Locale.ROOT).replace('/', '\\') : s;
    }

    public static boolean samePath(Path a, Path b) {
        return sameKey(a).equals(sameKey(b));
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    public static boolean isMac() {
        String o = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return o.startsWith("mac") || o.startsWith("darwin");
    }

    /** "~/x" -> the home folder's x (Python's expanduser). */
    public static Path expand(String s) {
        if (s.equals("~")) return Path.of(System.getProperty("user.home"));
        if (s.startsWith("~/") || s.startsWith("~\\")) return Path.of(System.getProperty("user.home"), s.substring(2));
        return Path.of(s);
    }

    // ── mod jars ──────────────────────────────────────────────────────────────────────────────────────────────────

    static final Pattern MODID = Pattern.compile("(?s)\\[\\[mods\\]\\].*?modId\\s*=\\s*\"([^\"]+)\"");
    static final long MAX_TOML = 4L << 20;

    /** The mod ids a jar declares (META-INF/neoforge.mods.toml or mods.toml), in file order. Throws when it is no jar. */
    public static List<String> jarModids(byte[] data) throws IOException {
        StringBuilder t = new StringBuilder();
        boolean any = false;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                any = true;
                String n = e.getName();
                if (n.equals("META-INF/neoforge.mods.toml") || n.equals("META-INF/mods.toml")) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    long total = 0;
                    for (int k; (k = z.read(buf)) > 0; ) {
                        total += k;
                        if (total > MAX_TOML) throw new IOException(n + " is too big");
                        b.write(buf, 0, k);
                    }
                    t.append(new String(b.toByteArray(), StandardCharsets.UTF_8));
                }
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("not a jar: " + e.getMessage());
        }
        if (!any) throw new IOException("not a jar");
        List<String> out = new ArrayList<>();
        Matcher m = MODID.matcher(t);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    public static List<String> jarModids(Path p) throws IOException {
        return jarModids(Files.readAllBytes(p));
    }

    static void mkdirs(Path p) {
        try {
            Files.createDirectories(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static boolean exists(Path p) {
        return Files.exists(p, LinkOption.NOFOLLOW_LINKS) || Files.exists(p);
    }
}
