package moddyfriends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** host, into fake CurseForge, Prism and Modrinth App instances and an official-launcher profile (tests/test_host.py). */
public class HostTest extends Case {
    int host(Path inst, String... extra) throws Exception {
        List<String> a = new ArrayList<>(List.of("host", "--instance", inst.toString(), "--name", "exampleplayer", "--yes",
                "--minecraft-dir", mc.toString()));
        a.addAll(List.of(extra));
        return cli(roots, null, a.toArray(new String[0]));
    }

    Map<String, Object> checkInstalled(Path game, String expectModdy) {
        List<String> names = Case.names(game.resolve("mods"));
        List<String> want = new ArrayList<>(List.of("automodpack-1.21.8.jar", "e4all-1.21.8.jar", "voicechat-1.21.8.jar"));
        if (expectModdy != null) want.add("moddingfromamod-" + expectModdy + "+mc1.21.8.jar");
        for (String n : want) T.check(names.contains(n), n + " installed");
        Map<String, Object> st = State.read(game);
        T.eq(List.of("host", "2026-12-02.1", "1.21.8", "21.8.57"), List.of(st.get("role"), st.get("bundle"), st.get("mc"), st.get("neoforge")));
        T.eq(Json.obj("name", "ExamplePlayer", "uuid", World.UUID), st.get("host"));
        List<String> got = new ArrayList<>();
        for (Object f : Json.list(st.get("files"))) got.add((String) Json.map(f).get("name"));
        got.sort(null);
        want.sort(null);
        T.eq(want, got);
        Invite.Invitation inv = invitation();
        T.eq(List.of("1.21.8", "21.8.57", "2026-12-02.1"), List.of(inv.mc, inv.neo, inv.bundle));
        T.eq(expectModdy, inv.moddy);
        T.eq(List.of("ExamplePlayer", World.UUID), List.of(inv.hostName, inv.hostUuid));
        return st;
    }

    public void testCurseforge() throws Exception {
        Path d = World.curseforge(cf, "My Pack", "1.21.8", "21.8.57");
        Files.write(d.resolve("mods/their-mod.jar"), World.jar("theirs", ""));
        Files.createDirectories(d.resolve("saves/World"));
        T.eq(0, host(d));
        checkInstalled(d, "1.0.9");
        T.check(java.util.Arrays.equals(World.jar("theirs", ""), Files.readAllBytes(d.resolve("mods/their-mod.jar"))), "theirs kept");
        T.contains(out(), "Add each friend to your friends list by their Java name: friends add NAME");
        T.contains(out(), "choose Open to LAN");
    }

    public void testPrismInstanceFolderOrItsGameFolder() throws Exception {
        Path d = World.prism(pr, "Friends", "1.21.8", "21.8.57");
        T.eq(0, host(d.resolve(".minecraft"), "--no-moddy"));
        checkInstalled(d.resolve(".minecraft"), null);
        log.clear();
        T.eq(0, host(d));
        checkInstalled(d.resolve(".minecraft"), "1.0.9");
    }

    public void testModrinthAppProfileJson() throws Exception {
        Path d = World.modrinthJson(mr, "old-style", "1.21.8", "21.8.57");
        T.eq(0, host(d));
        checkInstalled(d, "1.0.9");
    }

    public void testOfficialLauncherProfile() throws Exception {
        Path game = tmp.resolve("official-game");
        Files.createDirectories(game.resolve("mods"));
        Files.writeString(mc.resolve("launcher_profiles.json"), Json.compact(Json.obj("profiles", Json.obj("p1",
                Json.obj("name", "NeoForge", "lastVersionId", "neoforge-21.8.57", "gameDir", game.toString())))));
        List<Instances.Instance> found = Instances.discover(mc, List.of());
        T.eq(1, found.size());
        T.eq(List.of("1.21.8", "21.8.57", "p1"), List.of(found.get(0).mc, found.get(0).neoforge, found.get(0).profile));
        T.eq(0, cli(List.of(), null, "host", "--name", "exampleplayer", "--yes", "--minecraft-dir", mc.toString()));
        T.eq("p1", checkInstalled(game, "1.0.9").get("profile"));
    }

    public void testAnOlderCopyOfOurModIsMovedAsideOthersUntouched() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Files.write(d.resolve("mods/e4all-old.jar"), World.jar("e4all", "# old"));
        Files.write(d.resolve("mods/other.jar"), World.jar("other", ""));
        host(d);
        T.check(!Files.exists(d.resolve("mods/e4all-old.jar")), "moved");
        T.check(Files.isRegularFile(d.resolve("mods-replaced/e4all-old.jar")), "into mods-replaced");
        T.check(Files.isRegularFile(d.resolve("mods/other.jar")), "others stay");
    }

    public void testASecondRunChangesNothing() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        host(d);
        Map<String, Object> before = new HashMap<>();
        for (Path p : Files2.children(d.resolve("mods"))) before.put(p.getFileName().toString(), Files.getLastModifiedTime(p));
        long downloads = w.calls.stream().filter(c -> c.startsWith("https://")).count();
        log.clear();
        host(d);
        Map<String, Object> after = new HashMap<>();
        for (Path p : Files2.children(d.resolve("mods"))) after.put(p.getFileName().toString(), Files.getLastModifiedTime(p));
        T.eq(before, after);
        T.eq(downloads, w.calls.stream().filter(c -> c.startsWith("https://")).count());
        T.contains(out(), "already there");
    }

    public void testAnInstalledPinnedModdyIsKeptAndNamedInTheInvitation() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Map<String, Object> pre = Json.map(Json.map(Bundle.version(w.bundle, "1.21.8").get("moddy")).get("prerelease"));
        Files.write(d.resolve("mods").resolve((String) pre.get("asset")), w.blobs.get(pre.get("url")));
        host(d);
        T.eq("1.0.16", invitation().moddy);
        for (Object f : Json.list(State.read(d).get("files")))
            if ("moddy".equals(Json.map(f).get("key"))) T.eq(false, Json.map(f).get("ours"));
    }

    public void testWorlds() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        host(d, "--worlds", "isle");
        T.eq(List.of("isle"), invitation().worlds);
        T.check(Files.isRegularFile(d.resolve("mods/moddyisle-0.1.7+mc1.21.8.jar")), "isle installed");
        T.raises(Refuse.class, "no full release of Moddy Worlds arena", () -> host(d, "--worlds", "arena"));
        T.raises(Refuse.class, "need Moddy", () -> host(d, "--worlds", "isle", "--no-moddy"));
        T.raises(Refuse.class, "unknown moon", () -> host(d, "--worlds", "moon"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> at(Map<String, Object> m, String... keys) {
        Object o = m;
        for (String k : keys) o = ((Map<String, Object>) o).get(k);
        return (Map<String, Object>) o;
    }

    public void testAWorldNeedingANewerModdyIsRefusedBeforeAnythingIsWritten() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        at(w.bundle, "versions", "1.21.8", "worlds", "isle", "release").put("requires_core", "1.0.12");
        w.writeBundle();
        T.raises(Refuse.class, "isle 0.1.7 needs Moddy 1.0.12 or newer, and this install has Moddy 1.0.9",
                () -> host(d, "--worlds", "isle"));
        T.eq(List.of(), Case.names(d.resolve("mods")));
        T.eq(null, State.read(d));
        Map<String, Object> pre = at(w.bundle, "versions", "1.21.8", "moddy", "prerelease");
        Files.write(d.resolve("mods").resolve((String) pre.get("asset")), w.blobs.get(pre.get("url")));
        host(d, "--worlds", "isle");
        T.eq("1.0.16", invitation().moddy);
        T.eq(List.of("isle"), invitation().worlds);
    }

    public void testAnUnsupportedVersionIsRefusedWithTheList() throws Exception {
        Path d = World.curseforge(cf, "Old", "1.21.4", "21.4.161");
        String m = T.raises(Refuse.class, "Minecraft 1.21.4", () -> host(d));
        T.contains(m, "1.21.1, 1.21.8, 26.3");
        T.eq(List.of(), Case.names(d.resolve("mods")));
    }

    public void testMinecraft26WithAFourNumberNeoforge() throws Exception {
        Path d = World.curseforge(cf, "New", "26.3", "26.3.0.117");
        T.eq(0, host(d));
        Invite.Invitation inv = invitation();
        T.eq(List.of("26.3", "26.3.0.117", "1.0.9"), List.of(inv.mc, inv.neo, inv.moddy));
        T.check(Files.isRegularFile(d.resolve("mods/moddingfromamod-1.0.9+mc26.3.jar")), "moddy for 26.3");
    }

    public void testUnknownReleaseStatus() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Map<String, Object> md = at(w.bundle, "versions", "1.21.8", "moddy");
        md.put("unknown", md.get("release"));
        md.put("release", null);
        md.put("prerelease", null);
        Map<String, Object> iw = at(w.bundle, "versions", "1.21.8", "worlds", "isle");
        iw.put("unknown", iw.get("release"));
        iw.put("release", null);
        w.writeBundle();
        host(d);
        T.eq(null, invitation().moddy);
        T.contains(out(), "could not be checked");
        Map<String, Object> pre = Json.map(md.get("unknown"));
        Files.write(d.resolve("mods").resolve((String) pre.get("asset")), w.blobs.get(pre.get("url")));
        log.clear();
        host(d, "--worlds", "isle");
        T.eq("1.0.9", invitation().moddy);
        T.eq(List.of("isle"), invitation().worlds);
        T.contains(out(), "Moddy Worlds isle: whether 0.1.7 is a full release could not be checked");
    }

    public void testNoModdyForTheVersionSaysSo() throws Exception {
        Path d = World.curseforge(cf, "Old", "1.21.1", "21.1.268");
        T.eq(0, host(d));
        T.contains(out(), "Moddy is not available for Minecraft 1.21.1");
        T.eq(null, invitation().moddy);
    }

    public void testNameLookup() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        T.raises(Refuse.class, "no Java Edition account named 'nobody_here'",
                () -> cli("host", "--instance", d.toString(), "--name", "nobody_here", "--yes"));
        w.mojangDown = true;
        T.raises(Refuse.class, "could not be reached", () -> host(d));
        T.raises(Refuse.class, "not a Java Edition name", () -> cli("host", "--instance", d.toString(), "--name", "no", "--yes"));
        T.eq(List.of(), Case.names(d.resolve("mods")));
    }

    public void testDryRunWritesNothingAndPrintsTheLink() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        host(d, "--dry-run", "--worlds", "isle");
        int i = -1;
        for (int k = 0; k < log.size(); k++) if (log.get(k).startsWith("Dry run: the invitation link")) i = k;
        Invite.Invitation inv = Invite.decode(log.get(i + 1).strip());
        T.eq(List.of("1.21.8", "1.0.9", List.of("isle"), "2026-12-02.1"), List.of(inv.mc, inv.moddy, inv.worlds, inv.bundle));
        T.notContains(out(), "Done. Your invitation link");
        T.eq(List.of(), Case.names(d.resolve("mods")));
        T.eq(null, State.read(d));
    }

    /** F27: with no folder of bundles (a player's install), host reads the published current.json, and only that. */
    public void testHostReadsThePublishedBundle() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Core.Context c = ctx(roots);
        c.bundles = null;
        java.util.Map<String, String> hidden = new java.util.HashMap<>();
        hidden.put("--friends-file", null);
        Core.Args a = Cli.parse(new String[]{"host", "--instance", d.toString(), "--name", "exampleplayer", "--yes",
                "--minecraft-dir", mc.toString(), "--dry-run"}, hidden);
        Ask ask = new Ask(true, log::add, q -> {
            throw new AssertionError("asked " + q);
        });
        T.raises(Refuse.BadBundle.class, "Moddy Friends needs the internet", () -> Cli.dispatch(a, w, ask, log::add, c));
        w.blobs.put(Bundle.CURRENT_URL, Bundle.dumps(w.bundle).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        T.eq(0, Cli.dispatch(a, w, ask, log::add, c));
        int i = -1;
        for (int k = 0; k < log.size(); k++) if (log.get(k).startsWith("Dry run: the invitation link")) i = k;
        T.eq("2026-12-02.1", Invite.decode(log.get(i + 1).strip()).bundle);
        T.check(w.calls.contains(Bundle.CURRENT_URL), "current.json was read");
    }

    public void testSeveralInstancesNeedAChoiceWithYes() throws Exception {
        World.curseforge(cf, "A", "1.21.8", "21.8.57");
        World.prism(pr, "B", "1.21.8", "21.8.57");
        T.raises(Refuse.class, "name one with --instance", () -> cli("host", "--name", "exampleplayer", "--yes", "--minecraft-dir", mc.toString()));
    }

    public void testThePickerMarksUnsupportedInstancesAndNeverOffersThem() throws Exception {
        Path old = World.curseforge(cf, "Old Survival", "1.21.9", "21.9.16");
        World.prism(pr, "Friends", "1.21.8", "21.8.57");
        World.modrinthJson(mr, "Newer", "26.3", "26.3.0.117");
        T.eq(0, cli(roots, List.of("9", ""), "host", "--name", "exampleplayer", "--minecraft-dir", mc.toString(), "--dry-run"));
        T.contains(out(), "  - Old Survival  (CurseForge; Minecraft 1.21.9, NeoForge 21.9.16; " + old + ") -- not supported: "
                + "no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9");
        List<String> menu = new ArrayList<>();
        for (String l : log) if (l.startsWith("  1. ") || l.startsWith("  2. ") || l.startsWith("  3. ")) menu.add(l);
        T.eq(3, menu.size());
        T.check(menu.get(0).startsWith("  1. Friends") && menu.get(0).endsWith("(default)"), menu.toString());
        T.eq("  3. " + Core.NEW_GAME_LABEL, menu.get(2));
        T.notContains(String.join("\n", menu), "Old Survival");
        T.contains(out(), "Plan: Friends (Prism), Minecraft 1.21.8");
    }

    public void testOneSupportedInstanceIsTakenAndNoneMakesANewGame() throws Exception {
        World.curseforge(cf, "Old Survival", "1.21.3", "21.3.95");
        World.prism(pr, "Friends", "1.21.8", "21.8.57");
        T.eq(0, cli("host", "--name", "exampleplayer", "--yes", "--dry-run", "--minecraft-dir", mc.toString()));
        T.contains(out(), "not supported: no e4all build for NeoForge; no AutoModpack");
        T.contains(out(), "Plan: Friends (Prism)");
        log.clear();
        T.eq(0, cli(List.of(new Instances.Root("CurseForge", cf)), null, "host", "--name", "exampleplayer", "--yes",
                "--dry-run", "--minecraft-dir", mc.toString()));
        T.contains(out(), "  - Old Survival  (CurseForge");
        T.contains(out(), "not supported: no e4all build for NeoForge; no AutoModpack");
        T.contains(out(), "No NeoForge game here that Play with friends supports: this makes a new one for you");
        T.contains(out(), "Plan: a new game, Minecraft 26.3, NeoForge 26.3.0.117");
        T.check(!Files.exists(mc.resolve("instances")), "a dry run writes nothing");
    }

    public void testInstanceOfAnUnsupportedVersionGivesTheReason() throws Exception {
        Path d = World.curseforge(cf, "Old Survival", "1.21.9", "21.9.16");
        T.raises(Refuse.class, "Old Survival is Minecraft 1.21.9, which is not supported: no AutoModpack 5.0.0-rc.7 build for NeoForge "
                + "1.21.9. This installer supports 1.21.1, 1.21.8, 26.3", () -> host(d));
        T.eq(List.of(), w.calls);
    }

    public void testUninstallPutsBackTheJarsHostReplaced() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        byte[] svc = World.jar("voicechat", "# 2.6.27");
        Files.write(d.resolve("mods/voicechat-neoforge-2.6.27.jar"), svc);
        Files.write(d.resolve("mods/other.jar"), World.jar("other", ""));
        host(d);
        T.check(Files.isRegularFile(d.resolve("mods-replaced/voicechat-neoforge-2.6.27.jar")), "moved aside");
        T.eq("voicechat-neoforge-2.6.27.jar", Json.map(Json.list(State.read(d).get("replaced")).get(0)).get("name"));
        host(d);
        T.eq(1, Json.list(State.read(d).get("replaced")).size());
        log.clear();
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.eq(List.of("other.jar", "voicechat-neoforge-2.6.27.jar"), Case.names(d.resolve("mods")));
        T.check(java.util.Arrays.equals(svc, Files.readAllBytes(d.resolve("mods/voicechat-neoforge-2.6.27.jar"))), "same bytes");
        T.contains(out(), "put back voicechat-neoforge-2.6.27.jar (from mods-replaced/)");
    }

    public void testUninstallWithoutARecordOfReplacedJarsSaysSo() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Files.write(d.resolve("mods/e4all-old.jar"), World.jar("e4all", "# old"));
        host(d);
        Map<String, Object> st = Json.map(Json.parse(Files.readString(State.path(d))));
        st.remove("replaced");
        Files.writeString(State.path(d), Json.compact(st));
        log.clear();
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.contains(out(), "holds no list of the jars it moved to mods-replaced/");
        T.check(Files.isRegularFile(d.resolve("mods-replaced/e4all-old.jar")), "left");
    }

    public void testUninstallLeavesAReplacedJarThatChangedOrWhoseNameIsTaken() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        Files.write(d.resolve("mods/e4all-old.jar"), World.jar("e4all", "# old"));
        Files.write(d.resolve("mods/voicechat-old.jar"), World.jar("voicechat", "# old"));
        host(d);
        Files.writeString(d.resolve("mods-replaced/e4all-old.jar"), "changed");
        Files.writeString(d.resolve("mods/voicechat-old.jar"), "someone else's");
        log.clear();
        cli("uninstall", "--instance", d.toString(), "--yes");
        T.contains(out(), "mods-replaced/e4all-old.jar has changed");
        T.contains(out(), "mods/voicechat-old.jar already exists");
        T.eq("someone else's", Files.readString(d.resolve("mods/voicechat-old.jar")));
    }

    public void testATamperedReplacedRecordIsRefused() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        host(d);
        Map<String, Object> st = Json.map(Json.parse(Files.readString(State.path(d))));
        st.put("replaced", List.of(Json.obj("name", "../../evil.jar", "sha256", "0".repeat(64), "modids", List.of())));
        Files.writeString(State.path(d), Json.compact(st));
        T.raises(Refuse.class, "replaced-jar entry", () -> cli("uninstall", "--instance", d.toString(), "--yes"));
    }

    public void testNeoToMc() {
        String[][] rows = {{"21.8.57", "1.21.8"}, {"21.1.268", "1.21.1"}, {"21.11.48", "1.21.11"}, {"26.1.2.130", "26.1.2"},
                {"26.3.0.119", "26.3"}, {"26.2.0.95-beta", "26.2"}};
        for (String[] r : rows) T.eq(r[1], Instances.mcOfNeo(r[0]));
        T.eq(null, Instances.mcOfNeo("21.8"));
        T.eq(null, Instances.mcOfNeo(null));
    }

    public void testADownloadThatDoesNotMatchWritesNothing() throws Exception {
        Path d = World.curseforge(cf, "Pack", "1.21.8", "21.8.57");
        String url = (String) at(w.bundle, "versions", "1.21.8", "mods", "voicechat").get("url");
        byte[] bad = World.jar("voicechat", "# tampered");
        w.blobs.put(url, java.util.Arrays.copyOf(bad, (int) (long) (Long) at(w.bundle, "versions", "1.21.8", "mods", "voicechat").get("size")));
        T.raises(Refuse.class, "does not match the bundle's pin", () -> host(d));
        T.eq(List.of(), Case.names(d.resolve("mods")));
        T.eq(null, State.read(d));
    }

    // ── a new game made for the host (#22): no NeoForge game needed ─────────────────────────────────────────────────

    Path hostGame(String v) {
        return mc.resolve("instances").resolve("moddy-host-" + v);
    }

    public void testWithNoGameHostMakesANewOneWithItsOwnProfile() throws Exception {
        Files.writeString(mc.resolve("launcher_profiles.json"), Json.compact(Json.obj("profiles", Json.obj("mine",
                Json.obj("name", "Mine", "lastVersionId", "1.21.8")))));
        T.eq(0, cli(List.of(), null, "host", "--name", "exampleplayer", "--yes", "--mc", "1.21.8", "--minecraft-dir", mc.toString()));
        Path d = hostGame("1.21.8");
        Map<String, Object> st = checkInstalled(d, "1.0.9");
        T.eq(List.of("moddy-host-1.21.8", true), List.of(st.get("profile"), st.get("new_game")));
        T.check(Files.isRegularFile(d.resolve(Configs.E4ALL)), "e4all's Online Mode is set");
        T.eq(1, gameCalls.size());
        T.eq(List.of(mc.toString(), "1.21.8", "21.8.57", false), java.util.Arrays.asList(gameCalls.get(0)));
        Map<String, Object> profs = Json.map(Json.map(Json.parse(Files.readString(mc.resolve("launcher_profiles.json")))).get("profiles"));
        Map<String, Object> pr = Json.map(profs.get("moddy-host-1.21.8"));
        T.eq(List.of("Play with friends", "neoforge-21.8.57", d.toString()), List.of(pr.get("name"), pr.get("lastVersionId"), pr.get("gameDir")));
        T.eq(Json.obj("name", "Mine", "lastVersionId", "1.21.8"), profs.get("mine"));
        T.contains(out(), "No NeoForge game on this computer yet: this makes a new one for you");
        T.contains(out(), "Plan: a new game, Minecraft 1.21.8, NeoForge 21.8.57");
        T.contains(out(), "play \"Play with friends\"");
        // the same command again repairs it; uninstall takes back only what it put there
        Files.delete(d.resolve("mods/e4all-1.21.8.jar"));
        log.clear();
        T.eq(0, cli(List.of(), null, "host", "--name", "exampleplayer", "--yes", "--new-game", "--mc", "1.21.8",
                "--minecraft-dir", mc.toString()));
        T.contains(out(), "(already installed: this run repairs it)");
        T.check(Files.isRegularFile(d.resolve("mods/e4all-1.21.8.jar")), "put back");
        Files.createDirectories(d.resolve("saves/Our World"));
        T.eq(0, cli("uninstall", "--instance", d.toString(), "--yes"));
        T.eq(List.of(), Case.names(d.resolve("mods")));
        T.check(Files.isDirectory(d.resolve("saves/Our World")), "the world stays");
    }

    public void testANewGameWithoutMcTakesTheNewestFriendsVersionAndADryRunWritesNothing() throws Exception {
        T.eq(0, cli(List.of(), null, "host", "--name", "exampleplayer", "--yes", "--dry-run", "--minecraft-dir", mc.toString()));
        T.contains(out(), "Plan: a new game, Minecraft 26.3");
        T.eq(true, gameCalls.get(0)[3]);
        T.check(!Files.exists(mc.resolve("instances")), "nothing written");
        T.check(!Files.exists(mc.resolve("launcher_profiles.json")), "no profile");
    }

    public void testNewGameBesideAnInstanceAndItsRefusals() throws Exception {
        Path d = World.curseforge(cf, "My Pack", "1.21.8", "21.8.57");
        Files.writeString(mc.resolve("launcher_profiles.json"), "{\"profiles\": {}}");
        T.eq(0, cli(roots, null, "host", "--name", "exampleplayer", "--yes", "--new-game", "--mc", "1.21.8", "--minecraft-dir",
                mc.toString()));
        T.eq("host", State.read(hostGame("1.21.8")).get("role"));
        T.check(!Files.exists(State.path(d)), "the existing pack is left alone");
        T.raises(Refuse.class, "--instance and --new-game: choose one", () -> cli(roots, null, "host", "--instance", d.toString(),
                "--new-game", "--name", "exampleplayer", "--yes"));
        T.raises(Refuse.class, "--mc goes with a new game", () -> cli(roots, null, "host", "--instance", d.toString(),
                "--mc", "1.21.8", "--name", "exampleplayer", "--yes"));
        T.raises(Refuse.class, "a new game is Minecraft 1.21.9, which is not supported", () -> cli(roots, null, "host",
                "--new-game", "--mc", "1.21.9", "--name", "exampleplayer", "--yes", "--minecraft-dir", mc.toString()));
        // with a game here and the new one, the picker offers both and no second new game
        log.clear();
        T.eq(0, cli(List.of(new Instances.Root("CurseForge", cf)), List.of("", ""), "host", "--name", "exampleplayer",
                "--dry-run", "--minecraft-dir", mc.toString()));
        T.contains(out(), "Which game should your friends join?");
        T.contains(out(), "  1. Play with friends  (Minecraft Launcher; Minecraft 1.21.8");
        T.contains(out(), "  2. My Pack  (CurseForge");
        T.notContains(out(), Core.NEW_GAME_LABEL);
    }

    public void testANewGameFolderWeDidNotMakeIsRefused() throws Exception {
        Files.createDirectories(hostGame("1.21.8").resolve("saves"));
        T.raises(Refuse.class, "not made by this installer", () -> cli(List.of(), null, "host", "--name", "exampleplayer", "--yes",
                "--mc", "1.21.8", "--minecraft-dir", mc.toString()));
        Path g = hostGame("26.3");
        State.write(g, Json.obj("role", "guest", "bundle", "2026-12-02.1", "mc", "26.3", "neoforge", "26.3.0.117",
                "files", new ArrayList<Object>()));
        T.raises(Refuse.class, "belongs to another install", () -> cli(List.of(), null, "host", "--name", "exampleplayer", "--yes",
                "--mc", "26.3", "--minecraft-dir", mc.toString()));
        T.eq(0, gameCalls.size());
    }
}
