package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.eq;
import static moddyfriends.mod.core.TestMain.throwsOf;
import static moddyfriends.mod.core.TestMain.yes;

public class ConfigLinesTest {
    static final String E4ALL = "# Whether to enable offline mode (...)\nofflineMode = true\n"
            + "# Whether the offline mode warning has already been shown to the user\nofflineWarningShown = false\n"
            + "welcomeShown = false\nhideDomainInChat = false\n";

    public void testE4allLockEditsOnlyItsLines() {
        String out = ConfigLines.e4allLock(E4ALL);
        eq(E4ALL.replace("offlineMode = true", "offlineMode = false").replace("welcomeShown = false", "welcomeShown = true"), out);
        eq(out, ConfigLines.e4allLock(out));                        // already right: unchanged
        yes(ConfigLines.e4allLock(out) == out, "unchanged text is the same object, so the caller skips the write");
    }

    public void testE4allLockMissingKeysAndFile() {
        eq("offlineMode = false\nwelcomeShown = true\n", ConfigLines.e4allLock(""));
        eq("useBroker = true\nofflineMode = false\nwelcomeShown = true\n", ConfigLines.e4allLock("useBroker = true\n"));
        eq("a = 1\r\nofflineMode = false\r\nwelcomeShown = true\r\n", ConfigLines.e4allLock("a = 1\r\nofflineMode = true\r\n"));
        // an indented key (inside a table) or a longer key is not ours
        String t = "offlineModeX = true\n  offlineMode = true\nofflineMode=true\nwelcomeShown = true\n";
        eq("offlineModeX = true\n  offlineMode = true\nofflineMode=false\nwelcomeShown = true\n", ConfigLines.e4allLock(t));
    }

    public void testAmpEndpoint() {
        String conf = "bind-port: -1\nadvertised-endpoint-host: \"\"\nadvertised-endpoint-port: -1\n"
                + "modpack: {\n  advertised-endpoint-host: inner\n}\n";
        String out = ConfigLines.ampEndpoint(conf, "word-word.ca.e4mc.link", 25565);
        eq("bind-port: -1\nadvertised-endpoint-host: \"word-word.ca.e4mc.link\"\nadvertised-endpoint-port: 25565\n"
                + "modpack: {\n  advertised-endpoint-host: inner\n}\n", out);
        eq("word-word.ca.e4mc.link", ConfigLines.get(out, "advertised-endpoint-host"));
        eq("25565", ConfigLines.get(out, "advertised-endpoint-port"));
        eq(out, ConfigLines.ampEndpoint(out, "word-word.ca.e4mc.link", 25565));
        throwsOf(IllegalArgumentException.class, () -> ConfigLines.ampEndpoint(conf, "a\"b", 1));
        throwsOf(IllegalArgumentException.class, () -> ConfigLines.ampEndpoint(conf, "a\nb: c", 1));
    }
}
