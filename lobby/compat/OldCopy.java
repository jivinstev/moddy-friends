// SPDX-License-Identifier: MIT
//
// One copy of Moddy Friends' lobby code, driven line by line: the replay's stand-in for a player's game
// (tools/lobby-compat.py, docs/LOBBY_PROTOCOL.md "Old copies keep working"). Run with the copy on the class path:
//
//   java -cp <moddyfriends jar or compiled classes> lobby/compat/OldCopy.java
//
// It calls the copy's own moddyfriends.mod.core.Lobby by reflection, so a released jar is exercised exactly as it
// shipped: the call paths, the sign-in's server id, the request bodies and the parsing of the lobby's answers. One
// command per line on stdin, fields separated by a tab; one answer per line on stdout, "ok\t..." or "err\t<why>".
// Bodies travel base64-encoded (UTF-8) so a line is always one line.
//
//   call NAME                                  -> ok PATH          (Lobby.call(base, NAME)'s path)
//   serverId NONCE                             -> ok ID
//   sessionBody NAME NONCE                     -> ok BODY64
//   tokenBody TOKEN                            -> ok BODY64
//   advertiseBody TOKEN ADDRESS PORT MC AMP|- UUID[,UUID...]  -> ok BODY64
//   nonce BODY64 / token BODY64                -> ok VALUE, or ok - when the copy does not accept the answer
//   games BODY64                               -> ok N then N lines: host \t name \t address \t port \t mc \t amp|-
//                                                 (ok - when the copy does not accept the answer)
//
// What is not in the copy's core and is taken as fixed here: the HTTP framing (POST, Content-Type: application/json)
// and the challenge's body "{}", both in the mod's client/LobbyClient.
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

public class OldCopy {
    static Class<?> lobby;

    public static void main(String[] args) throws Exception {
        lobby = Class.forName("moddyfriends.mod.core.Lobby");
        java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(System.in, StandardCharsets.UTF_8));
        java.io.PrintStream out = new java.io.PrintStream(System.out, true, StandardCharsets.UTF_8);
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", -1);
            try {
                out.println(answer(f));
            } catch (Throwable t) {
                Throwable c = t instanceof java.lang.reflect.InvocationTargetException ? t.getCause() : t;
                out.println("err\t" + (c.getClass().getSimpleName() + ": " + c.getMessage()).replace('\n', ' ').replace('\t', ' '));
            }
        }
    }

    static Method m(String name, Class<?>... types) throws NoSuchMethodException {
        return lobby.getMethod(name, types);
    }

    static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    static String unb64(String s) {
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }

    static String answer(String[] f) throws Exception {
        switch (f[0]) {
            case "call": {
                URI u = (URI) m("call", URI.class, String.class).invoke(null, URI.create("http://lobby.invalid"), f[1]);
                return "ok\t" + u.getPath();
            }
            case "serverId":
                return "ok\t" + m("serverId", String.class).invoke(null, f[1]);
            case "sessionBody":
                return "ok\t" + b64((String) m("sessionBody", String.class, String.class).invoke(null, f[1], f[2]));
            case "tokenBody":
                return "ok\t" + b64((String) m("tokenBody", String.class).invoke(null, f[1]));
            case "advertiseBody": {
                Class<?> ad = Class.forName("moddyfriends.mod.core.Lobby$Ad");
                Constructor<?> c = ad.getDeclaredConstructor(String.class, int.class, String.class, String.class, List.class);
                List<String> allow = new ArrayList<>(Arrays.asList(f[6].split(",")));
                Object a = c.newInstance(f[2], Integer.parseInt(f[3]), f[4], "-".equals(f[5]) ? null : f[5], allow);
                return "ok\t" + b64((String) m("advertiseBody", String.class, ad).invoke(null, f[1], a));
            }
            case "nonce":
            case "token": {
                Object v = m(f[0], String.class).invoke(null, unb64(f[1]));
                return "ok\t" + (v == null ? "-" : v);
            }
            case "games": {
                Object v = m("games", String.class).invoke(null, unb64(f[1]));
                if (v == null) return "ok\t-";
                List<?> games = (List<?>) v;
                StringBuilder b = new StringBuilder("ok\t").append(games.size());
                for (Object g : games) {
                    b.append('\n');
                    RecordComponent[] rc = g.getClass().getRecordComponents();
                    for (int k = 0; k < rc.length; k++) {
                        Object x = rc[k].getAccessor().invoke(g);
                        b.append(k == 0 ? "" : "\t").append(x == null ? "-" : x);
                    }
                }
                return b.toString();
            }
            default:
                return "err\tunknown command " + f[0];
        }
    }
}
