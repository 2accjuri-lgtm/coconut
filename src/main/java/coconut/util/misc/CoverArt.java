package coconut.util.misc;

import coconut.Coconut;
import coconut.util.network.Async;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Holt das Albumbild zum laufenden Titel.
 *
 * <p>Windows gibt das Bild der Medien-Sitzung nur als WinRT-Datenstrom heraus, an den
 * PowerShell nicht herankommt. Darum wird es ueber die offene Suche von iTunes geholt:
 * Kuenstler und Titel hin, Bildadresse zurueck - ohne Konto und ohne Schluessel. Nach
 * draussen geht dabei nur, was gerade laeuft; wem das zu viel ist, schaltet die
 * Einstellung {@code cover} ab.
 *
 * <p>Gesucht und geladen wird nebenlaeufig. Die fertigen Bytes warten dann, bis der
 * Render-Faden sie abholt - eine Textur darf nur dort entstehen.
 */
public class CoverArt {
    private static final Identifier ID = Identifier.of("coconut", "media_cover");
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    /** Titel, zu dem gerade gesucht wird oder schon ein Bild liegt. */
    private volatile String wanted = "";

    private volatile byte[] pending;
    private volatile boolean failed;
    private boolean uploaded;

    /** Neuen Titel anmelden - laeuft nur an, wenn es wirklich ein anderer ist. */
    public void request(String artist, String track) {
        String key = artist + " - " + track;
        if (key.equals(wanted)) return;

        wanted = key;
        pending = null;
        failed = false;

        if (track.isBlank()) return;

        Async.execute(() -> search(key, artist, track));
    }

    public void clear() {
        wanted = "";
        pending = null;
        failed = false;
        drop();
    }

    /**
     * Die Kennung des fertigen Bildes, oder {@code null}, solange keines da ist.
     * Muss aus dem Render-Faden kommen - hier entsteht die Textur.
     */
    public Identifier texture() {
        byte[] bytes = pending;

        if (bytes != null) {
            pending = null;
            upload(bytes);
        }

        return uploaded ? ID : null;
    }

    public boolean searching() {
        return !wanted.isEmpty() && !uploaded && !failed;
    }

    // ------------------------------------------------------------------ Suchen und laden

    private void search(String key, String artist, String track) {
        try {
            String term = clean(artist) + " " + clean(track);
            String url = "https://itunes.apple.com/search?entity=song&limit=1&term="
                + URLEncoder.encode(term.trim(), StandardCharsets.UTF_8);

            String json = get(url, HttpResponse.BodyHandlers.ofString()).body();
            String art = field(json, "artworkUrl100");
            if (art.isEmpty()) {
                if (key.equals(wanted)) failed = true;
                return;
            }

            byte[] image = get(art.replace("100x100bb", "512x512bb"), HttpResponse.BodyHandlers.ofByteArray()).body();

            // In der Zwischenzeit kann laengst ein anderer Titel laufen
            if (!key.equals(wanted)) return;

            pending = image;
        } catch (Exception e) {
            if (key.equals(wanted)) failed = true;
        }
    }

    private static <T> HttpResponse<T> get(String url, HttpResponse.BodyHandler<T> handler) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(8))
            .header("User-Agent", "coconut")
            .GET()
            .build();

        return HTTP.send(request, handler);
    }

    /** Zusaetze wie "(feat. ...)" oder "- Remastered" verwaessern die Suche. */
    private static String clean(String text) {
        String out = text.replaceAll("\\(.*?\\)", " ").replaceAll("\\[.*?]", " ");

        int dash = out.indexOf(" - ");
        if (dash > 0) out = out.substring(0, dash);

        int comma = out.indexOf(',');
        if (comma > 0) out = out.substring(0, comma);

        return out.replaceAll("\\s+", " ").trim();
    }

    /** Erstes Vorkommen eines Textfeldes - die Antwort ist gross, aber flach genug. */
    private static String field(String json, String key) {
        int at = json.indexOf("\"" + key + "\":\"");
        if (at == -1) return "";

        int start = at + key.length() + 4;
        int end = json.indexOf('"', start);

        return end == -1 ? "" : json.substring(start, end).replace("\\/", "/");
    }

    // ------------------------------------------------------------------ Textur

    /**
     * Bild in eine Textur giessen.
     *
     * <p>{@code NativeImage.read} pocht auf PNG, die Bildersuche liefert aber JPEG. Also
     * wird selbst dekodiert - wie es auch {@code coconut.render.Texture} tut - und das
     * Ergebnis in ein leeres Bild derselben Groesse kopiert.
     */
    private void upload(byte[] bytes) {
        drop();

        ByteBuffer source = MemoryUtil.memAlloc(bytes.length);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            source.put(bytes).flip();

            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            IntBuffer channels = stack.mallocInt(1);

            STBImage.stbi_set_flip_vertically_on_load(false);
            ByteBuffer pixels = STBImage.stbi_load_from_memory(source, width, height, channels, 4);
            if (pixels == null) throw new IOException("Bild nicht lesbar: " + STBImage.stbi_failure_reason());

            try {
                NativeImage image = new NativeImage(NativeImage.Format.RGBA, width.get(0), height.get(0), false);
                MemoryUtil.memCopy(MemoryUtil.memAddress(pixels), image.imageId(), (long) width.get(0) * height.get(0) * 4);
                Coconut.mc.getTextureManager().registerTexture(ID, new NativeImageBackedTexture(() -> "coconut-cover", image));
                uploaded = true;
            } finally {
                STBImage.stbi_image_free(pixels);
            }
        } catch (Exception e) {
            failed = true;
        } finally {
            MemoryUtil.memFree(source);
        }
    }

    private void drop() {
        if (!uploaded) return;

        uploaded = false;
        try {
            Coconut.mc.getTextureManager().destroyTexture(ID);
        } catch (Exception ignored) {
            // Textur war schon weg
        }
    }
}
