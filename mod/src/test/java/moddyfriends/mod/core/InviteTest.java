package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;

public class InviteTest {
    static final String FP = "ab".repeat(32);

    public void testEndpoint() {
        eq(new Invite.Endpoint("word-word.ca.e4mc.link", 25565), Invite.endpoint("Word-Word.ca.e4mc.link"));
        eq(new Invite.Endpoint("x.ca.e4mc.link", 25570), Invite.endpoint("x.ca.e4mc.link:25570"));
        eq(null, Invite.endpoint("x.ca.e4mc.link:0"));
        eq(null, Invite.endpoint("localhost"));
        eq(null, Invite.endpoint("a b.link"));
        eq(null, Invite.endpoint("a.link\"; x"));
        eq(null, Invite.endpoint(null));
    }

    public void testText() {
        Invite.Endpoint e = Invite.endpoint("word-word.ca.e4mc.link");
        eq("word-word.ca.e4mc.link#amp1=" + FP, Invite.text(e, FP.toUpperCase()));
        eq("word-word.ca.e4mc.link", Invite.text(e, null));
        eq("x.link:25570#amp1=" + FP, Invite.text(Invite.endpoint("x.link:25570"), FP));
    }

    public void testFindFingerprint() {
        eq(FP, Invite.findFingerprint("Certificate fingerprint " + FP));
        String colons = String.join(":", java.util.Collections.nCopies(32, "AB"));
        eq(FP, Invite.findFingerprint("Certificate fingerprint: " + colons));
        eq(null, Invite.findFingerprint("Certificate fingerprint is not available."));
        eq(null, Invite.findFingerprint("ab".repeat(33)));
    }
}
