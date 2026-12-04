package moddyfriends.mod.core;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The mod's pure tests, with no test library (the pattern of java/test's TestMain): every public method named test* of
 * the classes listed here, each on a fresh instance. Exit 1 when anything failed.
 */
public final class TestMain {
    static final Class<?>[] CLASSES = {JsonTest.class, FriendsFileTest.class, JoinRuleTest.class, ConfigLinesTest.class,
            InviteTest.class, AmpApprovalTest.class, LobbyTest.class, AdvertiserTest.class, LobbySettingsTest.class, LogRuleTest.class};

    public static void main(String[] args) throws Exception {
        int pass = 0;
        List<String> failed = new ArrayList<>();
        for (Class<?> c : CLASSES) {
            Method[] ms = c.getMethods();
            Arrays.sort(ms, Comparator.comparing(Method::getName));
            for (Method m : ms) {
                if (!m.getName().startsWith("test") || m.getParameterCount() != 0) continue;
                String id = c.getSimpleName() + "." + m.getName();
                try {
                    m.invoke(c.getDeclaredConstructor().newInstance());
                    pass++;
                    System.out.println("ok    " + id);
                } catch (InvocationTargetException e) {
                    failed.add(id);
                    System.out.println("FAIL  " + id);
                    e.getCause().printStackTrace(System.out);
                }
            }
        }
        System.out.println(pass + " passed, " + failed.size() + " failed" + (failed.isEmpty() ? "" : ": " + failed));
        if (!failed.isEmpty() || pass == 0) System.exit(1);
    }

    static void eq(Object want, Object got) {
        if (want == null ? got != null : !want.equals(got)) {
            throw new AssertionError("want <" + want + "> got <" + got + ">");
        }
    }

    static void yes(boolean b, String what) {
        if (!b) throw new AssertionError(what);
    }

    static void throwsOf(Class<? extends Throwable> t, Runnable r) {
        try {
            r.run();
        } catch (Throwable x) {
            if (t.isInstance(x)) return;
            throw new AssertionError("want " + t.getSimpleName() + ", got " + x);
        }
        throw new AssertionError("want " + t.getSimpleName() + ", nothing thrown");
    }
}
