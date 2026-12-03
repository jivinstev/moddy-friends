package moddyfriends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Instance discovery on tests/helpers.py's fixture layouts, and the Modrinth App's app.db read by this installer's own
 * SQLite reader -- against databases Python's sqlite3 writes (rows over many pages, long values in overflow pages, a
 * column added later, rows still in the write-ahead log), compared with what Python's sqlite3 reads back.
 */
public class InstancesTest extends Case {
    public void testEveryLauncherLayout() throws Exception {
        World.curseforge(cf, "CF Pack", "1.21.8", "21.8.57");
        World.prism(pr, "Prism One", "26.3", "26.3.0.117");
        World.modrinthJson(mr, "MR Json", "1.21.1", "21.1.268");
        Path notNeo = cf.resolve("Fabric");
        Files.createDirectories(notNeo);
        Files.writeString(notNeo.resolve("minecraftinstance.json"), "{\"name\": \"Fabric\", \"baseModLoader\": {\"name\": \"fabric-0.16\"}}");
        Files.createDirectories(pr.resolve("broken"));
        Files.writeString(pr.resolve("broken/mmc-pack.json"), "{not json");
        List<String> got = new ArrayList<>();
        for (Instances.Instance i : Instances.discover(mc, roots)) got.add(i.launcher + "|" + i.name + "|" + i.mc + "|" + i.neoforge);
        T.eq(List.of("CurseForge|CF Pack|1.21.8|21.8.57", "Prism|Prism One|26.3|26.3.0.117", "Modrinth App|MR Json|1.21.1|21.1.268"), got);
    }

    public void testIdentify() throws Exception {
        Path p = World.prism(pr, "Friends", "1.21.8", "21.8.57");
        T.eq(Files2.sameKey(p.resolve(".minecraft")), Files2.sameKey(Instances.identify(p, mc, roots).gameDir));
        T.eq("Friends", Instances.identify(p.resolve(".minecraft"), mc, roots).name);
        T.eq(null, Instances.identify(tmp.resolve("nowhere"), mc, roots));
        Path empty = tmp.resolve("empty");
        Files.createDirectories(empty);
        T.eq(null, Instances.identify(empty, mc, roots));
    }

    /** A Modrinth App folder whose app.db Python writes with {@code script}; -> Python's own read of the rows. */
    List<Object> modrinthDb(Path app, String script) throws Exception {
        Files.createDirectories(app.resolve("profiles"));
        Object[] r = T.py(script, "-c", "import sqlite3, sys, json\ndb = sys.argv[1]\n"
                + "exec(sys.stdin.read())\n"
                + "con = sqlite3.connect(db)\n"
                + "print(json.dumps(con.execute('SELECT path, name, game_version, mod_loader, mod_loader_version FROM profiles"
                + " ORDER BY path').fetchall()))\n", app.resolve("app.db").toString());
        T.eq(0, r[0], (String) r[1]);
        String[] lines = ((String) r[1]).strip().split("\n");
        return Json.list(Json.parse(lines[lines.length - 1]));
    }

    static final String CREATE = "con = sqlite3.connect(db)\n"
            + "con.execute('CREATE TABLE IF NOT EXISTS profiles (path TEXT PRIMARY KEY, install_stage TEXT, name TEXT, "
            + "game_version TEXT, mod_loader TEXT, mod_loader_version TEXT)')\n";

    List<Object> javaRows(Path app) {
        List<Object> out = new ArrayList<>();
        try {
            for (Map<String, Object> row : Sqlite.rows(app.resolve("app.db"), "profiles"))
                out.add(new ArrayList<>(java.util.Arrays.asList(row.get("path"), row.get("name"), row.get("game_version"),
                        row.get("mod_loader"), row.get("mod_loader_version"))));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        out.sort((a, b) -> String.valueOf(((List<?>) a).get(0)).compareTo(String.valueOf(((List<?>) b).get(0))));
        return out;
    }

    public void testModrinthAppDatabaseAsTestHelpersWritesIt() throws Exception {
        Path app = mr.getParent();
        List<Object> want = modrinthDb(app, CREATE
                + "con.execute(\"INSERT INTO profiles VALUES ('new-style', 'installed', 'new-style', '1.21.8', 'neoforge', '21.8.57')\")\n"
                + "con.execute(\"INSERT INTO profiles VALUES ('fab', 'installed', 'Fab', '1.21.8', 'fabric', '0.16')\")\n"
                + "con.commit(); con.close()\n");
        T.eq(want, javaRows(app));
        Files.createDirectories(mr.resolve("new-style/mods"));
        List<String> found = new ArrayList<>();
        for (Instances.Instance i : Instances.discover(mc, roots)) found.add(i.name + "|" + i.mc + "|" + i.neoforge + "|" + i.launcher);
        T.eq(List.of("new-style|1.21.8|21.8.57|Modrinth App"), found);
        Instances.Instance i = Instances.identify(mr.resolve("new-style"), mc, roots);
        T.eq("new-style", i.name);
        T.eq(0, cli("host", "--instance", mr.resolve("new-style").toString(), "--name", "exampleplayer", "--yes"));
        T.check(Files.isRegularFile(mr.resolve("new-style/mods/essential-1.21.8.jar")), "host into a database profile");
    }

    public void testManyRowsLongValuesAndALaterColumn() throws Exception {
        Path app = mr.getParent();
        List<Object> want = modrinthDb(app, "con = sqlite3.connect(db)\n"
                + "con.execute('PRAGMA page_size = 1024')\n"
                + "con.execute('CREATE TABLE profiles (\\n  -- the app keeps more columns\\n  \"path\" TEXT NOT NULL, install_stage TEXT,"
                + " name TEXT, game_version TEXT, mod_loader TEXT, PRIMARY KEY (path))')\n"
                + "for k in range(400):\n"
                + "    con.execute('INSERT INTO profiles VALUES (?, ?, ?, ?, ?)', ('p%03d' % k, 'installed', ('Name %d ' % k) * (k % 7 * 90 + 1), '1.21.%d' % (k % 12), 'neoforge' if k % 3 else 'fabric'))\n"
                + "con.execute('ALTER TABLE profiles ADD COLUMN mod_loader_version TEXT')\n"
                + "con.execute(\"UPDATE profiles SET mod_loader_version = '21.8.' || substr(path, 2) WHERE path >= 'p200'\")\n"
                + "con.execute(\"INSERT INTO profiles VALUES ('zé', 'installed', 'café 中', '26.3', 'NeoForge', '26.3.0.117')\")\n"
                + "con.commit(); con.close()\n");
        T.eq(401, want.size());
        T.eq(want, javaRows(app));
    }

    public void testRowsStillInTheWriteAheadLogAreRead() throws Exception {
        Path app = mr.getParent();
        Object[] r = T.py(null, "-c", "import sqlite3, sys, time\n" + CREATE.replace("db)", "sys.argv[1])")
                + "con.execute('PRAGMA journal_mode=WAL')\n"
                + "con.execute(\"INSERT INTO profiles VALUES ('one', 'installed', 'One', '1.21.8', 'neoforge', '21.8.57')\")\n"
                + "con.commit()\n"
                + "con.execute('PRAGMA wal_checkpoint(TRUNCATE)')\n"
                + "con.execute(\"INSERT INTO profiles VALUES ('two', 'installed', 'Two', '1.21.8', 'neoforge', '21.8.57')\")\n"
                + "con.commit()\n"
                + "con.execute(\"INSERT INTO profiles VALUES ('three', 'installed', 'Three', '1.21.8', 'neoforge', '21.8.57')\")\n"
                + "print('ready', flush=True)\n"
                + "sys.stdout.close()\n"
                + "time.sleep(0.1)\n"
                + "import os; os._exit(0)\n", app.resolve("app.db").toString());
        T.eq(0, r[0], (String) r[1]);
        T.check(Files.isRegularFile(app.resolve("app.db-wal")), "the WAL is still there (the writer did not close)");
        List<String> paths = new ArrayList<>();
        for (Object row : javaRows(app)) paths.add((String) ((List<?>) row).get(0));
        T.eq(List.of("one", "two"), paths);         // "three" was never committed
    }

    public void testNotADatabaseIsNoInstanceAndNoCrash() throws Exception {
        Path app = mr.getParent();
        Files.writeString(app.resolve("app.db"), "SQLite format 3\0 but then nothing at all, which is not a database");
        T.eq(List.of(), Instances.modrinthDb(app));
        Files.write(app.resolve("app.db"), new byte[0]);
        T.eq(List.of(), Instances.modrinthDb(app));
    }

    public void testColumnsOfACreateStatement() throws Exception {
        List<String> got = new ArrayList<>();
        for (String[] c : Sqlite.columns("CREATE TABLE \"t\" ( id INTEGER PRIMARY KEY, [weird name] TEXT, `b` BLOB DEFAULT (x'00'),"
                + " c NUMERIC CHECK (c > 0), CONSTRAINT k UNIQUE (b, c) /* , d TEXT */ )"))
            got.add(c[0] + (c[1] != null ? "*" : ""));
        T.eq(List.of("id*", "weird name", "b", "c"), got);
    }
}
