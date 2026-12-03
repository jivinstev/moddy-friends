package moddyfriends;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * The real network: java.net.http, HTTPS only, and only to the hosts this installer has a reason to reach. A redirect is
 * followed only to another of those hosts (GitHub's release downloads redirect to its asset hosts). GITHUB_TOKEN, when
 * set, is sent to api.github.com only and never written anywhere.
 */
public final class HttpNet implements Net {
    public static final String UA = "moddy-friends";

    /** Every host the installer reads from. Anything else is refused before a connection is made. */
    public static final Set<String> HOSTS = Set.of(
            "api.github.com", "github.com",                                    // bundles, Moddy's releases
            "objects.githubusercontent.com", "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",                           // where release downloads redirect
            "cdn.modrinth.com",                                                // the bundle's mods, the host's other mods
            "api.modrinth.com",                                                // the host's other mods by hash (F12)
            "api.mojang.com", "sessionserver.mojang.com", "textures.minecraft.net",   // the host's name and face
            "piston-meta.mojang.com", "piston-data.mojang.com", "launchermeta.mojang.com", "launcher.mojang.com",
            "resources.download.minecraft.net", "libraries.minecraft.net",     // Minecraft's files, the Launcher's Java
            "maven.neoforged.net");                                            // NeoForge's installer

    private final HttpClient http;
    private final Map<String, Object> mem = new ConcurrentHashMap<>();
    private volatile BooleanSupplier cancelled = () -> false;

    public HttpNet() {
        http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(30)).build();
    }

    /** The windowed installer's Cancel: a download in flight stops at its next block. */
    public void cancelWith(BooleanSupplier c) {
        cancelled = c == null ? () -> false : c;
    }

    /** Refuses a URL that is not https on one of {@link #HOSTS}. -> the URI. */
    public static URI allowed(String url) throws IOException {
        URI u;
        try {
            u = new URI(url);
        } catch (URISyntaxException e) {
            throw new IOException("not a URL: " + url);
        }
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(u.getScheme()) || !HOSTS.contains(host) || u.getUserInfo() != null
                || (u.getPort() != -1 && u.getPort() != 443))
            throw new IOException("refused to download from " + (host.isEmpty() ? url : host)
                    + ": not a host this installer trusts");
        return u;
    }

    @Override
    public byte[] get(String url, long max, LongConsumer progress) throws IOException {
        URI u = allowed(url);
        for (int hop = 0; hop < 6; hop++) {
            HttpRequest.Builder rb = HttpRequest.newBuilder(u).timeout(Duration.ofMinutes(5)).header("User-Agent", UA);
            if ("api.github.com".equals(u.getHost())) {
                rb.header("Accept", "application/vnd.github+json");
                String tok = System.getenv("GITHUB_TOKEN");
                if (tok != null && !tok.isEmpty()) rb.header("Authorization", "Bearer " + tok);
            }
            HttpResponse<InputStream> r;
            try {
                r = http.send(rb.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Refuse.Cancelled();
            }
            int code = r.statusCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                r.body().close();
                String loc = r.headers().firstValue("Location").orElseThrow(() -> new IOException("a redirect with no Location"));
                u = allowed(u.resolve(loc).toString());
                continue;
            }
            try (InputStream in = r.body()) {
                if (code != 200) throw new Net.HttpStatus(code, url);
                long declared = r.headers().firstValueAsLong("Content-Length").orElse(-1);
                if (declared > max) throw new IOException(url + " is " + declared + " bytes, more than this installer takes");
                ByteArrayOutputStream out = new ByteArrayOutputStream(declared > 0 ? (int) Math.min(declared, 1 << 28) : 8192);
                byte[] buf = new byte[1 << 16];
                long total = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    if (cancelled.getAsBoolean()) throw new Refuse.Cancelled();
                    total += n;
                    if (total > max) throw new IOException(url + " is more than " + max + " bytes");
                    out.write(buf, 0, n);
                    if (progress != null) progress.accept(total);
                }
                return out.toByteArray();
            }
        }
        throw new IOException(url + ": too many redirects");
    }

    @Override
    public Object json(String url) throws IOException {
        Object v = mem.get(url);
        if (v == null) {
            v = Net.super.json(url);
            mem.put(url, v);
        }
        return v;
    }

    @Override
    public List<Object> githubReleases(String repo) throws IOException {
        return Net.pagedReleases(repo, path -> {
            try {
                return Json.parse(new String(get("https://api.github.com/" + path, MAX_JSON), StandardCharsets.UTF_8));
            } catch (Json.JsonError e) {
                throw new IOException("GitHub's answer is not JSON");
            }
        });
    }

    public static final String MODRINTH_API = "https://api.modrinth.com/v2/";

    @Override
    public Object modrinth(String path, Object body) throws IOException {
        String url = MODRINTH_API + path.replaceFirst("^/+", "");
        byte[] raw;
        if (body == null) raw = get(url, MAX_JSON);
        else {
            URI u = allowed(url);
            HttpRequest rq = HttpRequest.newBuilder(u).timeout(Duration.ofMinutes(2)).header("User-Agent", UA)
                    .header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.compact(body), StandardCharsets.UTF_8)).build();
            HttpResponse<byte[]> r;
            try {
                r = http.send(rq, HttpResponse.BodyHandlers.ofByteArray());       // a redirect is not followed (NEVER)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Refuse.Cancelled();
            }
            if (r.statusCode() != 200) throw new Net.HttpStatus(r.statusCode(), url);
            raw = r.body();
            if (raw.length > MAX_JSON) throw new IOException(url + " is more than " + MAX_JSON + " bytes");
        }
        try {
            return Json.parse(new String(raw, StandardCharsets.UTF_8));
        } catch (Json.JsonError e) {
            throw new IOException("Modrinth's answer is not JSON");
        }
    }

    @Override
    public Map<String, Object> mojangProfile(String name) throws IOException {
        byte[] raw;
        try {
            raw = get("https://api.mojang.com/users/profiles/minecraft/"
                    + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"), 1 << 16);
        } catch (Net.HttpStatus e) {
            if (e.code == 204 || e.code == 404) return null;
            throw new IOException("Mojang answered HTTP " + e.code);
        }
        String t = new String(raw, StandardCharsets.UTF_8).trim();
        if (t.isEmpty()) return null;
        Map<String, Object> d;
        try {
            d = Json.map(Json.parse(t));
        } catch (Json.JsonError e) {
            throw new IOException("Mojang's answer is not JSON");
        }
        return d != null && Json.truthy(d.get("id")) ? d : null;
    }
}
