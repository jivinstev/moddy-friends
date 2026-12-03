package moddyfriends;

/** A reason to stop before writing anything, said to the player as it is (Python: player-install's Refuse). */
public class Refuse extends RuntimeException {
    public Refuse(String msg) {
        super(msg);
    }

    /** An invitation this installer refuses, with the reason in words a player can act on. */
    public static final class BadInvite extends Refuse {
        public BadInvite(String msg) {
            super(msg);
        }
    }

    /** A bundle file off the schema, or one that cannot be found. */
    public static final class BadBundle extends Refuse {
        public BadBundle(String msg) {
            super(msg);
        }
    }

    /** A state file this installer did not write, or cannot read. */
    public static final class BadState extends Refuse {
        public BadState(String msg) {
            super(msg);
        }
    }

    /** The player pressed Cancel (the windowed installer) or Ctrl-C. */
    public static final class Cancelled extends Refuse {
        public Cancelled() {
            super("stopped");
        }
    }
}
