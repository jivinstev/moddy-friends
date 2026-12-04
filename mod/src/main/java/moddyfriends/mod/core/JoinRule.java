package moddyfriends.mod.core;

import java.util.UUID;

/**
 * Who may join the host's game (docs/FRIENDS_MOD_PLAN.md, "The join rule"), in order:
 * <ol>
 *   <li>the host themself: always;</li>
 *   <li>a uuid that is not a real account's (version 4; a made-up name's is version 3): refused;</li>
 *   <li>the list cannot be read: refused (and the host is told);</li>
 *   <li>a real account not on the list: refused with one generic line that names nobody ({@link #NOT_ON_LIST}; the
 *       host is told privately, with [Add as friend]);</li>
 *   <li>otherwise admitted.</li>
 * </ol>
 * The unreadable list is checked after the real-account rule so that a made-up account always hears the same words.
 * If Online Mode is ever off, every guest arrives with a made-up (version 3) uuid, so rule 2 refuses everyone: the
 * rule fails closed. Minecraft-free.
 */
public final class JoinRule {
    private JoinRule() {}

    public enum Verdict { ADMIT, NOT_REAL_ACCOUNT, LIST_UNREADABLE, NOT_A_FRIEND }

    public static final String NOT_REAL = "This game only lets in real Minecraft accounts.";
    /** The same words for everyone not on the list: a stranger who reaches the address learns no name. */
    public static final String NOT_ON_LIST = "You can't join this game.";
    public static final String UNREADABLE = "This game can't check its friends list right now, so nobody else can join. Ask the host to look at their screen.";

    public static Verdict decide(boolean isHost, UUID player, FriendsFile.Snapshot list) {
        if (isHost) return Verdict.ADMIT;
        if (player == null || player.version() != 4) return Verdict.NOT_REAL_ACCOUNT;
        if (list == null || !list.readable()) return Verdict.LIST_UNREADABLE;
        if (list.find(FriendsFile.hex(player)) == null) return Verdict.NOT_A_FRIEND;
        return Verdict.ADMIT;
    }

    /** The words the refused player reads; null for ADMIT. */
    public static String message(Verdict v, String hostName, String playerName) {
        switch (v) {
            case NOT_REAL_ACCOUNT: return NOT_REAL;
            case LIST_UNREADABLE: return UNREADABLE;
            case NOT_A_FRIEND: return NOT_ON_LIST;
            default: return null;
        }
    }
}
