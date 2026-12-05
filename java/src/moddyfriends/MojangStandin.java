package moddyfriends;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/**
 * The end-to-end tests' seam (tests/e2e/friends): Mojang's name check answered by the harness's stand-in on this
 * computer, every other read by the real network. Reached only through the hidden {@code --mojang-standin
 * http://127.0.0.1:PORT} option, which takes a loopback address and nothing else; a player never sets it.
 */
public final class MojangStandin implements Net {
    /** The only addresses taken: this computer, a port, no path. */
    public static final Pattern BASE = Pattern.compile("http://127\\.0\\.0\\.1:[0-9]{1,5}");

    private final Net real;
    private final String base;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public MojangStandin(Net real, String base) {
        if (base == null || !BASE.matcher(base).matches())
            throw new Refuse("--mojang-standin takes http://127.0.0.1:PORT and nothing else");
        this.real = real;
        this.base = base;
    }

    @Override
    public byte[] get(String url, long max, LongConsumer progress) throws IOException {
        return real.get(url, max, progress);
    }

    @Override
    public Object json(String url) throws IOException {
        return real.json(url);
    }

    @Override
    public List<Object> githubReleases(String repo) throws IOException {
        return real.githubReleases(repo);
    }

    @Override
    public Map<String, Object> mojangProfile(String name) throws IOException {
        URI u = URI.create(base + "/users/profiles/minecraft/"
                + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
        HttpResponse<String> r;
        try {
            r = http.send(HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refuse.Cancelled();
        }
        if (r.statusCode() == 204 || r.statusCode() == 404) return null;
        if (r.statusCode() != 200) throw new IOException("stand-in answered HTTP " + r.statusCode());
        Map<String, Object> d;
        try {
            d = Json.map(Json.parse(r.body().trim()));
        } catch (Json.JsonError e) {
            throw new IOException("the stand-in's answer is not JSON");
        }
        return d != null && Json.truthy(d.get("id")) ? d : null;
    }
}
