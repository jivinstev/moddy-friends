package moddyfriends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * F24: a Minecraft version NeoForge only ever had a beta (test) release for is never offered, and a game already on one is
 * shown with one plain line and cannot be picked: the bundle's {@code beta_only} says which (data, not code).
 */
public class BetaOnlyTest extends Case {
    static final String LINE = "Minecraft 1.21.6 only ever had a test version of NeoForge, so Moddy can't be added to it.";

    @Override
    public void setUp() throws Exception {
        super.setUp();
        w.makeSolo();
        w.bundle.put("beta_only", new ArrayList<Object>(List.of("1.21.6", "1.21.9")));
        Bundle.validate(w.bundle);
        w.writeBundle();
        Files.writeString(mc.resolve("launcher_profiles.json"), Json.compact(Json.obj("profiles", Json.obj())));
    }

    public void testTheLineIsTheBundles() {
        T.eq(LINE, Bundle.betaOnlyLine("1.21.6"));
        T.eq(List.of("1.21.6", "1.21.9"), Bundle.betaOnly(w.bundle));
        T.eq(LINE, Core.notOfferedLine(w.bundle, "1.21.6"));
        T.eq("Play with friends isn't ready for Minecraft 26.4 yet.", Core.notOfferedLine(w.bundle, "26.4"));
        T.eq("Minecraft 1.20.1 is older than Moddy supports.", Core.notOfferedLine(w.bundle, "1.20.1"));
        Map<String, Object> old = Json.map(Json.parse(Bundle.dumps(w.bundle)));
        old.remove("beta_only");                          // an older bundle has none, and still reads
        Bundle.validate(old);
        T.eq(List.of(), Bundle.betaOnly(old));
        T.eq("Play with friends isn't ready for Minecraft 1.21.6 yet.", Core.notOfferedLine(old, "1.21.6"));
    }

    public void testTheBundleNeverOffersOne() {
        Map<String, Object> b = Json.map(Json.parse(Bundle.dumps(w.bundle)));
        b.put("beta_only", new ArrayList<Object>(List.of("1.21.8")));
        T.raises(Refuse.class, "a beta-only version never is", () -> Bundle.validate(b));
        b.put("beta_only", new ArrayList<Object>(List.of("1.21.10")));          // Just Moddy's only
        T.raises(Refuse.class, "a beta-only version never is", () -> Bundle.validate(b));
        b.put("beta_only", new ArrayList<Object>(List.of("26.1", "1.21.6")));
        T.raises(Refuse.class, "not sorted", () -> Bundle.validate(b));
        b.put("beta_only", "1.21.6");
        T.raises(Refuse.class, "not a list", () -> Bundle.validate(b));
        Map<String, Object> s = Bundle.summarize(w.bundle);
        T.notContains(Json.compact(s), "1.21.9");      // in `unsupported`, but never put in front of anyone
        T.check(!Bundle.soloVersions(w.bundle).containsKey("1.21.6"), "never offered by Just Moddy");
    }

    public void testThePickerShowsTheLineAndNeverOffersIt() throws Exception {
        Path beta = World.prism(pr, "Old Survival", "1.21.6", "21.6.20-beta");
        World.curseforge(cf, "Friends", "1.21.8", "21.8.57");
        T.eq(0, cli(roots, List.of("9", ""), "host", "--name", "exampleplayer", "--minecraft-dir", mc.toString(), "--dry-run"));
        T.contains(out(), "  - Old Survival  (Prism; Minecraft 1.21.6, NeoForge 21.6.20-beta; ");
        T.contains(out(), ") -- " + LINE);
        List<String> menu = new ArrayList<>();
        for (String l : log) if (l.matches("  [0-9]+\\. .*")) menu.add(l);
        T.notContains(String.join("\n", menu), "Old Survival");
        T.check(Files.isDirectory(beta), "the game is left as it is");
    }

    public void testInstanceAndMcRefuseWithTheLine() throws Exception {
        Path d = World.prism(pr, "Old Survival", "1.21.6", "21.6.20-beta");
        T.eq(LINE, T.raises(Refuse.class, LINE, () -> cli(roots, null, "host", "--instance", d.toString(), "--name",
                "exampleplayer", "--yes", "--minecraft-dir", mc.toString())));
        T.eq(LINE, T.raises(Refuse.class, LINE, () -> cli(roots, null, "host", "--new-game", "--mc", "1.21.6", "--name",
                "exampleplayer", "--yes", "--minecraft-dir", mc.toString())));
        T.eq(LINE, T.raises(Refuse.class, LINE, () -> cli(roots, null, "solo", "--mc", "1.21.6", "--yes",
                "--minecraft-dir", mc.toString())));
        T.raises(Refuse.class, "invitation refused: " + LINE, () -> cli(roots, null, "join",
                w.code("mc", "1.21.6", "neo", "21.6.20-beta", "moddy", null), "--yes", "--minecraft-dir", mc.toString()));
        T.eq(List.of(), w.calls);                       // nothing fetched
        T.check(!Files.exists(mc.resolve("instances")), "nothing written");
    }

    public void testAnInstallOnOneCannotBeRepairedButCanBeRemoved() throws Exception {
        Path d = mc.resolve("instances/moddy-friends-exampleplayer-1.21.6");
        State.write(d, Json.obj("role", "guest", "bundle", "2026-12-02.1", "mc", "1.21.6", "neoforge", "21.6.20-beta",
                "host", Json.obj("name", "ExamplePlayer", "uuid", World.UUID), "moddy", null, "worlds", List.of(),
                "profile", "moddy-friends-exampleplayer-1.21.6", "files", List.of(), "replaced", List.of()));
        T.eq(LINE, T.raises(Refuse.class, LINE, () -> cli("repair", "--instance", d.toString(), "--yes")));
        T.eq(LINE, Core.unrepairable(w.bundle, State.read(d)));
        T.eq(null, Core.unrepairable(null, State.read(d)));       // no bundle: repair works as before
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.check(!Files.exists(State.path(d)), "removed");
    }
}
