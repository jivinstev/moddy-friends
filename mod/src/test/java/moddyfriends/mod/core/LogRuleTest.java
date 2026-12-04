package moddyfriends.mod.core;

import static moddyfriends.mod.core.TestMain.yes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The game's log names no player, account id, address or invite (F20, owner 2026-12-04). Reads the mod's own source
 * (the build runs this from mod/) and fails a log call whose arguments, outside its string literals, reach for one.
 */
public class LogRuleTest {
    static final Pattern CALL = Pattern.compile("\\bLOG\\.(?:info|warn|debug|error|trace)\\(");
    /** What an argument may not be: a name, an id, an address, an invite, a message or a folder that carries one. */
    static final Pattern FORBIDDEN = Pattern.compile(
            "getName\\(|getId\\(|\\.name\\(\\)|\\.uuid\\(\\)|\\.id\\(\\)|\\bhex\\b|uuidHex|\\binvite\\b|\\bdomain\\b"
            + "|\\.host\\(\\)|\\.port\\(\\)|origin\\(\\)|getTextName|getString\\(\\)|[Aa]ddress\\b|\\bname\\b|getFileName\\(");

    /** Each log call's arguments with every string and char literal blanked, up to its closing parenthesis. */
    static List<String> offenders(String source, String file) {
        List<String> out = new ArrayList<>();
        Matcher m = CALL.matcher(source);
        while (m.find()) {
            StringBuilder args = new StringBuilder();
            int depth = 1;
            char quote = 0;
            for (int i = m.end(); i < source.length() && depth > 0; i++) {
                char c = source.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) { quote = 0; args.append(c); }
                    continue;
                }
                if (c == '"' || c == '\'') { quote = c; args.append(c); continue; }
                if (c == '(') depth++;
                if (c == ')') depth--;
                if (depth > 0) args.append(c);
            }
            if (FORBIDDEN.matcher(args).find()) out.add(file + ": LOG(" + args.toString().replaceAll("\\s+", " ") + ")");
        }
        return out;
    }

    public void testTheRuleCatches() {
        yes(!offenders("LOG.info(\"join by {}\", profile.getName());", "x").isEmpty(), "a name");
        yes(!offenders("LOG.info(\"ready: {}\", invite);", "x").isEmpty(), "an invite");
        yes(!offenders("LOG.info(\"to {}:{}\", ep.host(), ep.port());", "x").isEmpty(), "an address");
        yes(offenders("LOG.info(\"the address is {} (name)\", v);", "x").isEmpty(), "words inside a literal are fine");
    }

    public void testNoLogLineNamesAnyone() throws IOException {
        Path root = Paths.get("src/main/java");
        yes(Files.isDirectory(root), "run from mod/: " + root.toAbsolutePath());
        List<String> bad = new ArrayList<>();
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> p.toString().endsWith(".java")).sorted().collect(Collectors.toList());
        }
        yes(files.size() > 10, "found the mod's source");
        for (Path f : files) bad.addAll(offenders(new String(Files.readAllBytes(f), StandardCharsets.UTF_8), f.toString()));
        yes(bad.isEmpty(), "log lines that may name a player, id, address or invite:\n  " + String.join("\n  ", bad));
    }
}
