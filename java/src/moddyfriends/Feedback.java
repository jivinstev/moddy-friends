package moddyfriends;

import java.util.function.Consumer;

/** Where the installer says what it is doing: a terminal, a test's list, or the window's progress screen. */
public interface Feedback {
    void log(String line);

    /** {@code done} of {@code total} units (bytes or files) of the step {@code label}; total 0 = unknown. */
    default void progress(String label, long done, long total) {}

    /** File {@code name} is in hand and checked (downloaded, from the cache, or already in place). */
    default void fileDone(String name) {}

    /** File {@code name} (one of the host's other mods) could not be had, and the install goes on without it. */
    default void fileSkipped(String name, String why) {}

    /** Throws {@link Refuse.Cancelled} once the player has pressed Cancel. */
    default void checkCancel() {}

    static Feedback of(Consumer<String> log) {
        return log::accept;
    }
}
