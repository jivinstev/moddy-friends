package moddyfriends;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/**
 * Every network read the installer makes, behind one interface, so the tests can put fixtures in its place
 * (moddy_friends/net.py). {@link HttpNet} is the real one: HTTPS only, to a fixed list of hosts.
 */
public interface Net {
    long MAX_JSON = 64L << 20;           // a manifest, a bundle, an asset index: far below this
    long MAX_FILE = 1L << 30;            // any single download

    /** Raised for an HTTP answer other than 200 (the Mojang lookup reads 204 and 404 as "no such account"). */
    final class HttpStatus extends IOException {
        public final int code;

        public HttpStatus(int code, String url) {
            super("HTTP " + code + " from " + url);
            this.code = code;
        }
    }

    /** The bytes at {@code url}; refuses more than {@code max} bytes. {@code progress} gets the bytes read so far. */
    byte[] get(String url, long max, LongConsumer progress) throws IOException;

    default byte[] get(String url, long max) throws IOException {
        return get(url, max, null);
    }

    /** A JSON document (cached per URL by the real one). */
    default Object json(String url) throws IOException {
        try {
            return Json.parse(new String(get(url, MAX_JSON), StandardCharsets.UTF_8));
        } catch (Json.JsonError e) {
            throw new IOException(url + ": not JSON (" + e.getMessage() + ")");
        }
    }

    /** Every release of a GitHub repository (api.github.com, 100 a page). */
    List<Object> githubReleases(String repo) throws IOException;

    /**
     * Modrinth's API, {@code https://api.modrinth.com/v2/<path>}: a GET, or a POST of {@code body} as JSON when it is not
     * null (F12: the host's mods looked up by hash, the guest's resolved by version id). -> the parsed answer.
     */
    Object modrinth(String path, Object body) throws IOException;

    /** {"id", "name"} for a Java account name, or null when there is no such account; IOException on trouble. */
    Map<String, Object> mojangProfile(String name) throws IOException;

    /** Pages through api.github.com's release list with {@code api(path)}. */
    static List<Object> pagedReleases(String repo, IoFunction<String, Object> api) throws IOException {
        List<Object> out = new ArrayList<>();
        for (int page = 1; ; page++) {
            List<Object> got = Json.list(api.apply("repos/" + repo + "/releases?per_page=100&page=" + page));
            if (got == null) throw new IOException("GitHub's answer is not a list");
            out.addAll(got);
            if (got.size() < 100) return out;
        }
    }

    @FunctionalInterface
    interface IoFunction<A, B> {
        B apply(A a) throws IOException;
    }
}
