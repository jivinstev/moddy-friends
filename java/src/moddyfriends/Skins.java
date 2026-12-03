package moddyfriends;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * A player's face from their skin, for the window: the profile from sessionserver.mojang.com (by account id), the skin
 * from textures.minecraft.net (over HTTPS, whatever scheme the profile names), and the 8x8 face with the hat layer
 * over it. Nothing else is read, nothing is kept, and any trouble just means no face.
 */
public final class Skins {
    static final Pattern TEXTURE = Pattern.compile("https?://textures\\.minecraft\\.net/texture/([0-9a-f]{16,128})");

    private Skins() {}

    /** The 8x8 face (hat over it) of account {@code uuid} (32 hex digits), or null. */
    public static BufferedImage face(Net net, String uuid) {
        try {
            if (uuid == null || !Invite.UUID_RE.matcher(uuid).matches()) return null;
            Map<String, Object> prof = Json.map(net.json("https://sessionserver.mojang.com/session/minecraft/profile/" + uuid));
            String url = skinUrl(prof);
            if (url == null) return null;
            return faceOf(net.get(url, 1 << 20));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The skin's URL in a sessionserver profile, rewritten to HTTPS, or null when it names none on Mojang's host. */
    static String skinUrl(Map<String, Object> prof) {
        List<Object> props = prof == null ? null : Json.list(prof.get("properties"));
        for (Object po : props == null ? List.of() : props) {
            Map<String, Object> p = Json.map(po);
            if (p == null || !"textures".equals(p.get("name")) || !(p.get("value") instanceof String)) continue;
            String js = new String(Base64.getDecoder().decode((String) p.get("value")), StandardCharsets.UTF_8);
            Map<String, Object> skin = Json.map(Json.mapOrEmpty(Json.map(Json.parse(js)), "textures").get("SKIN"));
            String u = skin == null ? null : Json.str(skin.get("url"));
            var m = u == null ? null : TEXTURE.matcher(u);
            if (m != null && m.matches()) return "https://textures.minecraft.net/texture/" + m.group(1);
        }
        return null;
    }

    /** The face of a skin PNG (64x64 or the old 64x32): the 8x8 at (8,8), the hat at (40,8) drawn over it. */
    public static BufferedImage faceOf(byte[] png) throws IOException {
        BufferedImage skin = ImageIO.read(new ByteArrayInputStream(png));
        if (skin == null || skin.getWidth() != 64 || (skin.getHeight() != 64 && skin.getHeight() != 32))
            throw new IOException("not a skin");
        // Minecraft's own rule for an old 64x32 skin (its "Notch transparency hack"): when the whole overlay half,
        // x 32-64 and y 0-32, has no see-through pixel, that layer is not drawn. Such skins often fill the hat with
        // solid black: Notch's own does. A 64x64 skin's hat is drawn as it is.
        boolean hat = skin.getHeight() == 64 || !opaque(skin, 32, 0, 32, 32);
        BufferedImage out = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++) {
                int base = skin.getRGB(8 + x, 8 + y) | 0xff000000;
                int over = skin.getRGB(40 + x, 8 + y);
                int a = hat ? over >>> 24 : 0;
                out.setRGB(x, y, a == 0 ? base : blend(base, over, a));
            }
        return out;
    }

    static boolean opaque(BufferedImage img, int x0, int y0, int w, int h) {
        for (int y = y0; y < y0 + h; y++)
            for (int x = x0; x < x0 + w; x++)
                if ((img.getRGB(x, y) >>> 24) < 128) return false;
        return true;
    }

    static int blend(int under, int over, int a) {
        int r = (((over >> 16) & 0xff) * a + ((under >> 16) & 0xff) * (255 - a)) / 255;
        int g = (((over >> 8) & 0xff) * a + ((under >> 8) & 0xff) * (255 - a)) / 255;
        int b = ((over & 0xff) * a + (under & 0xff) * (255 - a)) / 255;
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }
}
