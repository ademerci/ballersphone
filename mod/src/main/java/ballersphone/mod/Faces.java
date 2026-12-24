package ballersphone.mod;

import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** Köpfe der Kontakte aus den Skins von Mojang. */
final class Faces {
    private static final String HOST = "https://textures.minecraft.net/texture/";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Map<String, BufferedImage> FACES = new HashMap<>();
    private static final Set<String> ASKED = new HashSet<>();

    private Faces() {}

    static BufferedImage get(String id) {
        return FACES.get(id);
    }

    static void load(String id, String url) {
        // Die Adresse kommt vom Server; nur Mojang darf angefragt werden.
        if (url == null || !url.startsWith(HOST) || !ASKED.add(id + url)) return;
        HTTP.sendAsync(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).build(),
                HttpResponse.BodyHandlers.ofByteArray()).thenAccept(r -> {
            try {
                BufferedImage skin = ImageIO.read(new ByteArrayInputStream(r.body()));
                if (skin == null || skin.getWidth() < 64) return;
                int s = skin.getWidth() / 64;
                BufferedImage face = new BufferedImage(8 * s, 8 * s, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = face.createGraphics();
                g.drawImage(skin.getSubimage(8 * s, 8 * s, 8 * s, 8 * s), 0, 0, null);
                g.drawImage(skin.getSubimage(40 * s, 8 * s, 8 * s, 8 * s), 0, 0, null);
                g.dispose();
                Minecraft.getInstance().execute(() -> {
                    FACES.put(id, face);
                    Phone.dirty = true;
                });
            } catch (java.io.IOException e) {
                // Ohne Skin zeigt die Oberfläche den Anfangsbuchstaben.
            }
        });
    }
}
