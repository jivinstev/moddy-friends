package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;
import static moddyfriends.mod.core.TestMain.yes;

import java.util.List;
import java.util.Map;

public class AmpApprovalTest {
    static final String FP = "ab".repeat(32);
    static final String OTHER = "cd".repeat(32);
    static final String OLD = "first-word.ca.e4mc.link:25565";
    static final String NEW = "second-word.ca.e4mc.link:25565";

    static String known(String origin, String fp) {
        return "{\n  \"hosts\": {\n    \"" + origin + "\": {\n      \"fingerprint\": \"" + fp + "\",\n      \"reason\": \"ADDRESS_PIN\"\n    }\n  }\n}";
    }

    static String conn(String origin, String approved) {
        return "{\n  \"connection\": {\n    \"origin\": \"" + origin + "\",\n    \"endpoint\": \"" + origin + "\",\n"
                + "    \"connectionMode\": \"HOLEPUNCH\"" + (approved == null ? "" : ",\n    \"approvedOrigins\": " + approved) + "\n  },\n"
                + "  \"secrets\": {\n    \"" + origin + "\": {\n      \"secret\": \"s3cr3t\",\n      \"timestamp\": 1764800000000\n    }\n  }\n}";
    }

    static AmpApproval.Pin invite() {
        return AmpApproval.fromAddress("Second-Word.ca.e4mc.link#amp1=" + FP.toUpperCase());
    }

    public void testFromAddress() {
        eq(new AmpApproval.Pin(NEW, FP), invite());
        eq(new AmpApproval.Pin("x.e4mc.link:25570", FP), AmpApproval.fromAddress("x.e4mc.link:25570#amp1=" + FP));
        String colons = String.join(":", java.util.Collections.nCopies(32, "ab"));
        eq(new AmpApproval.Pin("x.e4mc.link:25565", FP), AmpApproval.fromAddress("x.e4mc.link#other=1#amp1=" + colons));
        eq(null, AmpApproval.fromAddress("x.e4mc.link"));                       // no pin
        eq(null, AmpApproval.fromAddress("x.e4mc.link#other=1"));               // another mod's metadata only
        eq(null, AmpApproval.fromAddress("x.e4mc.link#amp1=" + FP + "#amp1=" + FP)); // twice: malformed
        eq(null, AmpApproval.fromAddress("x.e4mc.link#amp1=abc"));              // not a fingerprint
        eq(null, AmpApproval.fromAddress("x.e4mc.link#amp1"));
        eq(null, AmpApproval.fromAddress("#amp1=" + FP));
        eq(null, AmpApproval.fromAddress("bad host#amp1=" + FP));
        eq(null, AmpApproval.fromAddress(null));
    }

    public void testMatchApprovesTheNewAddressAndPinsIt() {
        AmpApproval.Plan p = AmpApproval.plan(invite(), known(OLD, FP), Map.of("pack1", conn(OLD, "[\"" + OLD + "\"]")));
        Map<String, Object> k = map(Json.parse(p.knownHosts()));
        Map<String, Object> e = map(map(k.get("hosts")).get(NEW));
        eq(FP, e.get("fingerprint"));
        eq("ADDRESS_PIN", e.get("reason"));
        eq(FP, map(map(k.get("hosts")).get(OLD)).get("fingerprint"));           // the old pin stays
        Map<String, Object> c = map(Json.parse(p.connections().get("pack1")));
        eq(List.of(OLD, NEW), map(c.get("connection")).get("approvedOrigins"));
        eq(OLD, map(c.get("connection")).get("origin"));                        // AutoModpack moves it itself
        eq(1764800000000L, map(map(c.get("secrets")).get(OLD)).get("timestamp")); // everything else kept
        eq(Json.parse(conn(OLD, "[\"" + OLD + "\", \"" + NEW + "\"]")), Json.parse(p.connections().get("pack1")));
    }

    public void testNoApprovedListKeepsThePacksOwnOrigin() {
        AmpApproval.Plan p = AmpApproval.plan(invite(), known(OLD, FP), Map.of("pack1", conn(OLD, null)));
        eq(List.of(OLD, NEW), map(map(Json.parse(p.connections().get("pack1"))).get("connection")).get("approvedOrigins"));
    }

    public void testNoMatchTouchesNoPack() {
        AmpApproval.Plan p = AmpApproval.plan(invite(), known(OLD, OTHER), Map.of("pack1", conn(OLD, "[\"" + OLD + "\"]")));
        eq(Map.of(), p.connections());
        yes(p.knownHosts() != null, "the new address is still pinned to the invite's certificate, as adding it would");
        // a pack with no pin at all
        p = AmpApproval.plan(invite(), null, Map.of("pack1", conn(OLD, "[\"" + OLD + "\"]")));
        eq(Map.of(), p.connections());
    }

    public void testNewAddressPinnedElsewhereChangesNothing() {
        String k = "{\"hosts\": {\"" + OLD + "\": {\"fingerprint\": \"" + FP + "\"}, \"" + NEW + "\": {\"fingerprint\": \"" + OTHER + "\"}}}";
        AmpApproval.Plan p = AmpApproval.plan(invite(), k, Map.of("pack1", conn(OLD, "[\"" + OLD + "\"]")));
        yes(p.changesNothing(), "AutoModpack's own pin mismatch screen stands");
    }

    public void testNoPinInTheAddressChangesNothing() {
        yes(AmpApproval.plan(null, known(OLD, FP), Map.of("pack1", conn(OLD, null))).changesNothing(), "no invite, no change");
    }

    public void testMissingStore() {
        AmpApproval.Plan p = AmpApproval.plan(invite(), null, Map.of());       // the first join: nothing synced yet
        eq(FP, map(map(map(Json.parse(p.knownHosts())).get("hosts")).get(NEW)).get("fingerprint"));
        eq(Map.of(), p.connections());
    }

    public void testCorruptStore() {
        yes(AmpApproval.plan(invite(), "{\"hosts\": ", Map.of("pack1", conn(OLD, null))).changesNothing(), "damaged known-hosts");
        yes(AmpApproval.plan(invite(), "[]", Map.of("pack1", conn(OLD, null))).changesNothing(), "not an object");
        yes(AmpApproval.plan(invite(), "{\"hosts\": []}", Map.of("pack1", conn(OLD, null))).changesNothing(), "hosts not a map");
        // a damaged pack file is skipped; a good one beside it is still approved
        AmpApproval.Plan p = AmpApproval.plan(invite(), known(OLD, FP), Map.of("bad", "{\"connection\": {", "good", conn(OLD, null),
                "odd", "{\"connection\": {\"origin\": \"" + OLD + "\", \"approvedOrigins\": \"x\"}}"));
        eq(List.of("good"), List.copyOf(p.connections().keySet()));
    }

    public void testAlreadyApproved() {
        AmpApproval.Plan p = AmpApproval.plan(invite(), known(OLD, FP) .replace("}\n  }\n}", "},\n    \"" + NEW
                + "\": {\"fingerprint\": \"" + FP + "\", \"reason\": \"ADDRESS_PIN\"}\n  }\n}"),
                Map.of("pack1", conn(OLD, "[\"" + OLD + "\", \"" + NEW + "\"]")));
        yes(p.changesNothing(), "already pinned and approved: no write");
    }

    public void testLegacyBarePin() {
        String k = "{\"hosts\": {\"" + OLD + "\": \"" + FP + "\"}}";             // AutoModpack reads a bare string as TOFU
        AmpApproval.Plan p = AmpApproval.plan(invite(), k, Map.of("pack1", conn(OLD, null)));
        eq(List.of("pack1"), List.copyOf(p.connections().keySet()));
        eq(FP, map(map(Json.parse(p.knownHosts())).get("hosts")).get(OLD));      // kept exactly as it was
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }
}
