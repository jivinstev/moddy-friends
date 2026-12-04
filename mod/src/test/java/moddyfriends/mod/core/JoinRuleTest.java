package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

public class JoinRuleTest {
    static final UUID FRIEND = UUID.fromString("c1c7616c-14ca-4789-8bca-4f68d898a387");
    static final UUID STRANGER = UUID.fromString("76d044e9-9bee-4cb6-a3bd-cf83b385ab93");
    /** What an offline-mode server gives the name wishcraft0002: version 3. */
    static final UUID MADE_UP = UUID.nameUUIDFromBytes("OfflinePlayer:wishcraft0002".getBytes(StandardCharsets.UTF_8));

    static FriendsFile.Snapshot list() {
        return new FriendsFile.Snapshot(FriendsFile.Status.OK,
                List.of(new FriendsFile.Friend(FriendsFile.hex(FRIEND), "wishcraft0002", "")), null);
    }

    static final FriendsFile.Snapshot BAD = new FriendsFile.Snapshot(FriendsFile.Status.UNREADABLE, List.of(), "x");

    public void testOrder() {
        eq(JoinRule.Verdict.ADMIT, JoinRule.decide(true, MADE_UP, BAD));          // the host, always
        eq(JoinRule.Verdict.ADMIT, JoinRule.decide(false, FRIEND, list()));
        eq(JoinRule.Verdict.NOT_A_FRIEND, JoinRule.decide(false, STRANGER, list()));
        eq(JoinRule.Verdict.NOT_REAL_ACCOUNT, JoinRule.decide(false, MADE_UP, list()));
        eq(JoinRule.Verdict.NOT_REAL_ACCOUNT, JoinRule.decide(false, null, list()));
        eq(JoinRule.Verdict.LIST_UNREADABLE, JoinRule.decide(false, FRIEND, BAD));
        eq(JoinRule.Verdict.NOT_REAL_ACCOUNT, JoinRule.decide(false, MADE_UP, BAD));
        eq(JoinRule.Verdict.NOT_A_FRIEND, JoinRule.decide(false, FRIEND,
                new FriendsFile.Snapshot(FriendsFile.Status.MISSING, List.of(), null)));
    }

    public void testMadeUpUuidIsVersion3() {
        eq(3, MADE_UP.version());
        // the impersonation case: the friend's own NAME, offline, is a different (version 3) uuid
        eq(JoinRule.Verdict.NOT_REAL_ACCOUNT, JoinRule.decide(false, MADE_UP, list()));
    }

    public void testWords() {
        eq("This game only lets in real Minecraft accounts.", JoinRule.message(JoinRule.Verdict.NOT_REAL_ACCOUNT, "h", "p"));
        // one generic line for everyone not on the list: it names neither the host nor the player (F18)
        eq("You can't join this game.", JoinRule.message(JoinRule.Verdict.NOT_A_FRIEND, "wishcraft0001", "wishcraft0002"));
        eq("You can't join this game.", JoinRule.message(JoinRule.Verdict.NOT_A_FRIEND, null, "someone"));
        eq(null, JoinRule.message(JoinRule.Verdict.ADMIT, "h", "p"));
    }
}
