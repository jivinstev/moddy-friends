package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class LobbySettingsTest {
    public void testDefaultOnAndRoundTrip() throws Exception {
        Path friends = Files.createTempDirectory("mf-lobby").resolve("moddy-friends").resolve("friends.json");
        Path f = LobbySettings.path(friends);
        eq(friends.toAbsolutePath().resolveSibling("lobby.json"), f);
        eq(new LobbySettings.Snapshot(LobbySettings.Status.MISSING, true), LobbySettings.read(f));
        LobbySettings.write(f, false);
        eq("{\"schema\": 1, \"listed\": false}\n", Files.readString(f, StandardCharsets.UTF_8));
        eq(new LobbySettings.Snapshot(LobbySettings.Status.OK, false), LobbySettings.read(f));
        LobbySettings.write(f, true);
        eq(true, LobbySettings.read(f).listed());
    }

    public void testDamagedMeansOff() throws Exception {
        eq(new LobbySettings.Snapshot(LobbySettings.Status.UNREADABLE, false), LobbySettings.parse("{"));
        eq(false, LobbySettings.parse("{\"schema\": 2, \"listed\": true}").listed());
        eq(false, LobbySettings.parse("{\"schema\": 1, \"listed\": \"yes\"}").listed());
        eq(true, LobbySettings.parse("{\"schema\": 1, \"listed\": true, \"other\": 1}").listed());
        Path f = Files.createTempDirectory("mf-lobby").resolve("lobby.json");
        Files.writeString(f, "garbage", StandardCharsets.UTF_8);
        eq(false, LobbySettings.read(f).listed());
        LobbySettings.write(f, true);                                        // the host can always set it again
        eq(true, LobbySettings.read(f).listed());
    }
}
