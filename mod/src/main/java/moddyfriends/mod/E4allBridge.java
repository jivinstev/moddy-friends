package moddyfriends.mod;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import moddyfriends.mod.core.ConfigLines;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Everything that touches e4all, which this mod never changes (F16) and never compiles against: its config FILE
 * before e4all reads it, and its running values by reflection. Every path degrades safely: e4all absent, renamed or
 * changed means a log line (once) and no crash, and the join rule still refuses every made-up account.
 */
public final class E4allBridge {
    public static final Logger LOG = LoggerFactory.getLogger("moddyfriends");
    private static final AtomicBoolean WARNED_REFLECT = new AtomicBoolean();
    private static final AtomicBoolean WARNED_SESSION = new AtomicBoolean();

    private E4allBridge() {}

    public enum Online { NO_E4ALL, ON, TURNED_BACK_ON, STUCK_OFF, LEFT_ALONE_FOR_A_TEST }

    /**
     * A test seam only (the VM proof of the join rule's fail-closed case): with this JVM property the Online Mode lock
     * does nothing, so e4all's own setting stands and the join rule alone must refuse made-up accounts. Logged loudly.
     */
    static boolean lockDisabledForTest() {
        return Boolean.getBoolean("moddyfriends.testOnlyLeaveOnlineModeAlone");
    }

    /**
     * Fixes {@code config/e4all/e4all.toml} on disk, before e4all reads it: Online Mode on, the welcome (Discord)
     * message already shown. Edits only those two lines; creates the file only when e4all is installed.
     */
    public static void lockOnDisk(Path configDir, boolean e4allInstalled) {
        Path f = configDir.resolve("e4all").resolve("e4all.toml");
        if (lockDisabledForTest()) {
            LOG.warn("moddyfriends: TEST ONLY: the Online Mode lock is OFF (moddyfriends.testOnlyLeaveOnlineModeAlone); e4all.toml left as it is");
            return;
        }
        try {
            String text = Files.exists(f) ? Files.readString(f, StandardCharsets.UTF_8) : null;
            if (text == null && !e4allInstalled) return;
            String fixed = ConfigLines.e4allLock(text == null ? "" : text);
            if (fixed.equals(text)) {
                LOG.info("moddyfriends: e4all.toml already has Online Mode on, the welcome message off and Dialtone and voice on");
                return;
            }
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling("e4all.toml.moddyfriends.tmp");
            Files.writeString(tmp, fixed, StandardCharsets.UTF_8);
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            LOG.info("moddyfriends: e4all.toml set to offlineMode = false, welcomeShown = true, dialtonePlayerEnabled, dialtoneHostEnabled and voiceP2PEnabled = true{}",
                    text != null && "true".equals(ConfigLines.get(text, "offlineMode")) ? " (Online Mode was OFF; turned back on)" : "");
        } catch (Exception e) {
            LOG.warn("moddyfriends: could not fix e4all.toml ({}); Online Mode is checked again when the world opens", e.toString());
        }
    }

    private static Class<?> find(String name) {
        for (ClassLoader cl : new ClassLoader[]{E4allBridge.class.getClassLoader(), Thread.currentThread().getContextClassLoader()}) {
            if (cl == null) continue;
            try {
                return Class.forName(name, true, cl);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // try the next loader
            }
        }
        return null;
    }

    private static Object trackedValue(String key) throws ReflectiveOperationException {
        Class<?> c = find("link.e4all.Config");
        if (c == null) return null;
        Object cfg = c.getField("INSTANCE").get(null);
        return c.getField(key).get(cfg);
    }

    private static Object value(Object tracked) throws ReflectiveOperationException {
        return tracked.getClass().getMethod("value").invoke(tracked);
    }

    private static void setValue(Object tracked, Object v) throws ReflectiveOperationException {
        for (Method m : tracked.getClass().getMethods()) {
            if (m.getName().equals("setValue") && m.getParameterCount() == 2 && m.getParameterTypes()[1] == boolean.class) {
                m.invoke(tracked, v, true);
                return;
            }
        }
        throw new NoSuchMethodException("setValue(Object, boolean)");
    }

    /**
     * e4all's in-memory Online Mode: set back on (and saved) when it is off. A best effort: when it cannot be read or
     * set, the answer is STUCK_OFF only if it was read as off; NO_E4ALL when e4all (or its Config) is not there.
     */
    public static Online keepOnlineModeOn() {
        if (lockDisabledForTest()) return Online.LEFT_ALONE_FOR_A_TEST;
        try {
            Object off = trackedValue("offlineMode");
            if (off == null) return Online.NO_E4ALL;
            Object welcome = trackedValue("welcomeShown");
            if (welcome != null && Boolean.FALSE.equals(value(welcome))) setValue(welcome, Boolean.TRUE);
            if (!Boolean.TRUE.equals(value(off))) return Online.ON;
            setValue(off, Boolean.FALSE);
            if (Boolean.TRUE.equals(value(off))) return Online.STUCK_OFF;
            LOG.warn("moddyfriends: e4all's Online Mode was OFF; turned it back on");
            return Online.TURNED_BACK_ON;
        } catch (Throwable t) {
            if (WARNED_REFLECT.compareAndSet(false, true)) {
                LOG.warn("moddyfriends: e4all's settings could not be read ({}); the join rule still refuses made-up accounts", t.toString());
            }
            return Online.NO_E4ALL;
        }
    }

    /** The domain e4all's relay gave this session (e.g. word-word.ca.e4mc.link), or null when it is not hosting. */
    public static String assignedDomain() {
        try {
            Class<?> sm = find("link.e4all.SessionManager");
            if (sm == null) return null;
            Object session = sm.getMethod("current").invoke(null);
            if (session == null) return null;
            Field state = session.getClass().getField("state");
            Object st = state.get(session);
            if (st != null && (st.toString().startsWith("STOP"))) return null;
            Object d = session.getClass().getField("assignedDomain").get(session);
            return d instanceof String s && !s.isEmpty() ? s : null;
        } catch (Throwable t) {
            if (WARNED_SESSION.compareAndSet(false, true)) {
                LOG.warn("moddyfriends: e4all's session could not be read ({}); the invite and AutoModpack's address are not set", t.toString());
            }
            return null;
        }
    }
}
