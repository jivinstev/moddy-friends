package moddyfriends.mod.core;

import java.util.UUID;

/**
 * Who may join the host's game (docs/FRIENDS_MOD_PLAN.md, "The join rule"), in order:
 * <ol>
 *   <li>the host themself: always;</li>
 *   <li>a uuid that is not a real account's (version 4; a made-up name's is version 3): refused;</li>
 *   <li>the list cannot be read: refused (and the host is told);</li>
 *   <li>a real account not on the list: refused (the host is told privately, with [Add as friend]);</li>
 *   <li>otherwise admitted.</li>
 * </ol>
 * Every refusal reads the same one line, {@link #REFUSED}: whoever reaches the address learns nothing about why, whose
 * game it is or whose list it is (the owner's decision, 2026-12-04). The host's private chat line says why.
 * If Online Mode is ever off, every guest arrives with a made-up (version 3) uuid, so rule 2 refuses everyone: the
 * rule fails closed. Minecraft-free.
 */
public final class JoinRule {
    private JoinRule() {}

    public enum Verdict { ADMIT, NOT_REAL_ACCOUNT, LIST_UNREADABLE, NOT_A_FRIEND }

    /** The one line every refused player reads, whatever the reason. */
    public static final String REFUSED = "You can't join this game.";

    public static Verdict decide(boolean isHost, UUID player, FriendsFile.Snapshot list) {
        if (isHost) return Verdict.ADMIT;
        if (player == null || player.version() != 4) return Verdict.NOT_REAL_ACCOUNT;
        if (list == null || !list.readable()) return Verdict.LIST_UNREADABLE;
        if (list.find(FriendsFile.hex(player)) == null) return Verdict.NOT_A_FRIEND;
        return Verdict.ADMIT;
    }

    /** The words the refused player reads: {@link #REFUSED} for every refusal, null for ADMIT. */
    public static String message(Verdict v) {
        return v == Verdict.ADMIT ? null : REFUSED;
    }
}
