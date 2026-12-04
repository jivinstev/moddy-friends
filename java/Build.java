import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Builds the windowed installer with nothing but a JDK (21 or newer): no Gradle, no wrapper jar (this repository keeps
 * no binaries), no dependency.
 *
 * <pre>
 *   java java/Build.java            compile, test, jar  (from the repository's root)
 *   java java/Build.java jar        compile and jar only
 *   java java/Build.java test [NAME...]   compile and run the tests (only the named test classes, if given)
 *   java java/Build.java drive      compile, jar, and java/build/desktop-drive.jar: the agent CI drives the real window
 *                                   with on a desktop (java/drive/; never part of the installer)
 * </pre>
 *
 * Output: java/build/moddy-friends.jar (Java 21 bytecode, Main-Class moddyfriends.Main, the bundles/ inside it,
 * every entry dated 1980-02-01 so the same sources give the same jar).
 */
public class Build {
    static final Path ROOT = Path.of(".").toAbsolutePath().normalize();
    static final Path SRC = ROOT.resolve("java/src"), TEST = ROOT.resolve("java/test"), RES = ROOT.resolve("java/resources");
    static final Path OUT = ROOT.resolve("java/build"), CLASSES = OUT.resolve("classes"), TEST_CLASSES = OUT.resolve("test-classes");
    static final Path JAR = OUT.resolve("moddy-friends.jar");
    static final Path DRIVE_SRC = ROOT.resolve("java/drive"), DRIVE_CLASSES = OUT.resolve("drive-classes");
    static final Path DRIVE_JAR = OUT.resolve("desktop-drive.jar");
    static final FileTime EPOCH = FileTime.fromMillis(318211200000L);     // 1980-02-01: the oldest a zip entry can say

    public static void main(String[] args) throws Exception {
        if (!Files.isDirectory(SRC)) {
            System.err.println("Build: run it from the repository's root (java java/Build.java)");
            System.exit(2);
        }
        String task = args.length > 0 ? args[0] : "all";
        compile(SRC, CLASSES, List.of());
        resources();
        switch (task) {
            case "jar": jar(); break;
            case "drive": jar(); drive(); break;
            case "test": test(List.of(args).subList(1, args.length)); break;
            case "all": test(List.of()); jar(); break;
            default:
                System.err.println("Build: unknown task " + task + " (all, jar, test, drive)");
                System.exit(2);
        }
    }

    static List<String> sources(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().toList();
        }
    }

    static void compile(Path src, Path out, List<Path> cp) throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            System.err.println("Build: this Java has no compiler: run it with a JDK (21 or newer)");
            System.exit(2);
        }
        clean(out);
        Files.createDirectories(out);
        List<String> a = new ArrayList<>(List.of("--release", "21", "-encoding", "UTF-8", "-Xlint:all,-serial,-this-escape",
                "-Werror", "-d", out.toString()));
        if (!cp.isEmpty()) {
            a.add("-cp");
            a.add(String.join(java.io.File.pathSeparator, cp.stream().map(Path::toString).toList()));
        }
        a.addAll(sources(src));
        if (javac.run(null, null, null, a.toArray(new String[0])) != 0) {
            System.err.println("Build: compiling " + ROOT.relativize(src) + " failed");
            System.exit(1);
        }
    }

    /** The bundles (and java/resources, when there is one) into the classes, with bundles/index.txt listing them. */
    static void resources() throws IOException {
        Path dest = CLASSES.resolve("bundles");
        Files.createDirectories(dest);
        StringBuilder idx = new StringBuilder();
        try (Stream<Path> s = Files.list(ROOT.resolve("bundles"))) {
            for (Path p : s.sorted().toList()) {
                String n = p.getFileName().toString();
                if (!n.endsWith(".json")) continue;
                Files.copy(p, dest.resolve(n));
                idx.append(n, 0, n.length() - 5).append('\n');
            }
        }
        Files.writeString(dest.resolve("index.txt"), idx.toString(), StandardCharsets.UTF_8);
        // where to look for a Java, the one source the launch scripts and the paste line are written from (JavaFinder)
        Files.createDirectories(CLASSES.resolve("moddyfriends"));
        Files.copy(ROOT.resolve("launchers/java-places.txt"), CLASSES.resolve("moddyfriends/java-places.txt"),
                StandardCopyOption.REPLACE_EXISTING);
        if (Files.isDirectory(RES)) {
            try (Stream<Path> s = Files.walk(RES)) {
                for (Path p : s.sorted().toList()) {
                    Path d = CLASSES.resolve(RES.relativize(p).toString());
                    if (Files.isDirectory(p)) Files.createDirectories(d);
                    else Files.copy(p, d);
                }
            }
        }
    }

    static void jar() throws IOException {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "moddyfriends.Main");
        mf.getMainAttributes().putValue("Created-By", "java/Build.java");
        writeJar(mf, CLASSES, JAR);
    }

    /** The desktop drive (a Java agent), compiled against the installer's classes, which it finds on the class path. */
    static void drive() throws IOException {
        compile(DRIVE_SRC, DRIVE_CLASSES, List.of(CLASSES));
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().putValue("Premain-Class", "moddyfriends.drive.Drive");
        mf.getMainAttributes().putValue("Created-By", "java/Build.java");
        writeJar(mf, DRIVE_CLASSES, DRIVE_JAR);
    }

    static void writeJar(Manifest mf, Path classes, Path jarFile) throws IOException {
        Files.createDirectories(OUT);
        Path tmp = OUT.resolve(jarFile.getFileName() + ".part");
        try (OutputStream o = Files.newOutputStream(tmp); JarOutputStream j = new JarOutputStream(o)) {
            JarEntry me = new JarEntry("META-INF/MANIFEST.MF");
            me.setLastModifiedTime(EPOCH);
            j.putNextEntry(me);
            mf.write(j);
            j.closeEntry();
            List<Path> files;
            try (Stream<Path> s = Files.walk(classes)) {
                files = s.filter(Files::isRegularFile).sorted().toList();
            }
            for (Path p : files) {
                JarEntry e = new JarEntry(classes.relativize(p).toString().replace('\\', '/'));
                e.setLastModifiedTime(EPOCH);
                j.putNextEntry(e);
                Files.copy(p, j);
                j.closeEntry();
            }
        }
        Files.move(tmp, jarFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        System.out.println("Build: " + ROOT.relativize(jarFile) + " (" + Files.size(jarFile) / 1024 + " KiB)");
    }

    static void test(List<String> only) throws Exception {
        compile(TEST, TEST_CLASSES, List.of(CLASSES));
        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String> cmd = new ArrayList<>(List.of(javaExe, "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8", "-cp",
                CLASSES + java.io.File.pathSeparator + TEST_CLASSES, "moddyfriends.TestMain"));
        cmd.addAll(only);
        int rc = new ProcessBuilder(cmd).inheritIO().start().waitFor();
        if (rc != 0) System.exit(rc);
    }

    static void clean(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(x);
        }
    }
}
