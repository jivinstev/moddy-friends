package moddyfriends.mod.client;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import moddyfriends.mod.E4allBridge;
import moddyfriends.mod.core.AmpApproval;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;

/**
 * A friend joining with an invite ({@code domain#amp1=<fingerprint>}): before the game connects (so before
 * AutoModpack's login check), the rule in {@link AmpApproval} is applied to AutoModpack's own state files, so a host's
 * new session address is let through without the "New server address" screen when the friend's copy of that host's
 * pack is pinned to the same certificate. It changes no AutoModpack code: it finds AutoModpack's data folder by asking
 * AutoModpack (by reflection) and edits two JSON files the way AutoModpack itself does (under AutoModpack's own lock
 * files, then a write to a temporary file and an atomic rename).
 *
 * <p>Fail safe: any doubt (AutoModpack absent or changed, a lock held, a file that does not read, an I/O error) means
 * it changes nothing more, and AutoModpack's own screens stand. It never blocks the join.
 */
public final class AmpInvite {
    private AmpInvite() {}

    private static final String RESOLVER = "pl.skidam.automodpack_core.storage.DataRootResolver";
    private static final long LOCK_WAIT_MS = 1500;

    /** Called with the address exactly as the player typed or pasted it, before vanilla parses it. */
    public static void beforeConnect(String rawAddress) {
        beforeConnect(rawAddress, true);
    }

    /** As above; with {@code logAddress} false (a join from the lobby) no log line names the address. */
    public static void beforeConnect(String rawAddress, boolean logAddress) {
        try {
            AmpApproval.Pin pin = AmpApproval.fromAddress(rawAddress);
            if (pin == null) return;
            if (!ModList.get().isLoaded("automodpack_mod") && !ModList.get().isLoaded("automodpack")) return;
            Path root = dataRoot();
            if (root == null) return;
            apply(root, pin, logAddress);
        } catch (Throwable t) {
            E4allBridge.LOG.warn("moddyfriends: invite: AutoModpack's approvals were left as they are ({})", t.toString());
        }
    }

    /** AutoModpack's data root for this game, as AutoModpack itself resolves it; null when that cannot be asked. */
    static Path dataRoot() {
        try {
            Class<?> c = find(RESOLVER);
            if (c == null) {
                E4allBridge.LOG.warn("moddyfriends: invite: AutoModpack's storage could not be found; its approvals are left as they are");
                return null;
            }
            Method resolve = c.getMethod("resolve", Path.class);
            Object location = resolve.invoke(null, FMLPaths.GAMEDIR.get());
            Object root = location.getClass().getMethod("root").invoke(location);
            return root instanceof Path p ? p : null;
        } catch (Throwable t) {
            E4allBridge.LOG.warn("moddyfriends: invite: AutoModpack's data folder could not be read ({}); its approvals are left as they are", t.toString());
            return null;
        }
    }

    private static Class<?> find(String name) {
        for (ClassLoader cl : new ClassLoader[]{AmpInvite.class.getClassLoader(), Thread.currentThread().getContextClassLoader()}) {
            if (cl == null) continue;
            try {
                return Class.forName(name, true, cl);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // the next loader
            }
        }
        return null;
    }

    /** Reads, decides and writes under AutoModpack's own locks. Package-private for a test against a folder. */
    static AmpApproval.Plan apply(Path root, AmpApproval.Pin pin) throws IOException {
        return apply(root, pin, true);
    }

    static AmpApproval.Plan apply(Path root, AmpApproval.Pin pin, boolean logAddress) throws IOException {
        Path known = root.resolve("known-hosts.json");
        Path packs = root.resolve("packs");
        List<Locked> held = new ArrayList<>();
        try {
            Locked kl = Locked.take(root.resolve("known-hosts.json.lock"));
            if (kl == null) return skip("AutoModpack's known-hosts file is busy");
            held.add(kl);
            String knownText = read(known);
            if (knownText == null && Files.exists(known, LinkOption.NOFOLLOW_LINKS)) return skip("known-hosts is not a regular file");
            Map<String, String> conns = new LinkedHashMap<>();
            Map<String, Path> files = new LinkedHashMap<>();
            if (Files.isDirectory(packs, LinkOption.NOFOLLOW_LINKS)) {
                List<Path> dirs = new ArrayList<>();
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(packs)) {
                    for (Path d : ds) if (Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS)) dirs.add(d);
                }
                dirs.sort(null);
                for (Path d : dirs) {
                    Path f = d.resolve("connection.json");
                    if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) continue;
                    Locked pl = Locked.take(d.resolve("connection.json.lock"));
                    if (pl == null) {
                        E4allBridge.LOG.info("moddyfriends: invite: pack {} is busy; left as it is", d.getFileName());
                        continue;
                    }
                    held.add(pl);
                    String t = read(f);
                    if (t == null) continue;
                    conns.put(d.getFileName().toString(), t);
                    files.put(d.getFileName().toString(), f);
                }
            }
            AmpApproval.Plan plan = AmpApproval.plan(pin, knownText, conns);
            if (logAddress) {
                for (String n : plan.notes()) E4allBridge.LOG.info("moddyfriends: invite {}: {}", pin.origin(), n);
            } else {                                    // the notes name addresses: only what changed, as counts
                E4allBridge.LOG.info("moddyfriends: lobby join: AutoModpack pin {}, {} pack(s) approved",
                        plan.knownHosts() != null ? "added" : "unchanged", plan.connections().size());
            }
            if (plan.knownHosts() != null) writeAtomic(known, plan.knownHosts());   // the pin first, then approvals
            for (Map.Entry<String, String> w : plan.connections().entrySet()) writeAtomic(files.get(w.getKey()), w.getValue());
            return plan;
        } finally {
            for (Locked l : held) l.close();
        }
    }

    private static AmpApproval.Plan skip(String why) {
        E4allBridge.LOG.info("moddyfriends: invite: {}; AutoModpack's approvals are left as they are", why);
        return new AmpApproval.Plan(null, Map.of(), List.of(why));
    }

    private static String read(Path f) throws IOException {
        if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) return null;
        return Files.readString(f, StandardCharsets.UTF_8);
    }

    static void writeAtomic(Path f, String text) throws IOException {
        Path tmp = f.resolveSibling(f.getFileName() + ".moddyfriends.tmp");
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ch.write(java.nio.ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)));
            ch.force(true);
        }
        try {
            Files.move(tmp, f, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** One of AutoModpack's lock files, held the way AutoModpack holds it (a whole-file lock on a channel). */
    private record Locked(FileChannel channel, FileLock lock) implements AutoCloseable {
        static Locked take(Path lockFile) throws IOException {
            Files.createDirectories(lockFile.getParent());
            FileChannel ch = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            long end = System.currentTimeMillis() + LOCK_WAIT_MS;
            try {
                while (true) {
                    FileLock l;
                    try {
                        l = ch.tryLock();
                    } catch (OverlappingFileLockException e) {
                        l = null;                                       // this game holds it right now
                    }
                    if (l != null) return new Locked(ch, l);
                    if (System.currentTimeMillis() > end) break;
                    Thread.sleep(50);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ch.close();
            return null;
        }

        @Override
        public void close() {
            try {
                lock.release();
            } catch (IOException ignored) {
                // closing the channel releases it too
            }
            try {
                channel.close();
            } catch (IOException ignored) {
                // nothing more to do
            }
        }
    }
}
