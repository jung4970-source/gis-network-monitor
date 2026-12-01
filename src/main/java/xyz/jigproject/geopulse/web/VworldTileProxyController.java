package xyz.jigproject.geopulse.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Server-side VWorld WMTS Tile Proxy.
 * Keeps VWORLD_API_KEY strictly on the backend (never exposed in browser JS/HTML)
 * and forwards Base, midnight, Satellite, Hybrid, and gray tiles with HTTP caching.
 */
@RestController
@RequestMapping("/api/tiles")
public class VworldTileProxyController {

    private static final Map<String, String> LAYER_EXT = Map.of(
            "Base", "png",
            "midnight", "png",
            "Satellite", "jpeg",
            "Hybrid", "png",
            "gray", "png"
    );

    private final String apiKey;
    private final HttpClient httpClient;

    public VworldTileProxyController(@Value("${vworld.api-key:}") String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @GetMapping("/{layer}/{z}/{y}/{x}")
    public ResponseEntity<byte[]> proxyTile(
            @PathVariable String layer,
            @PathVariable int z,
            @PathVariable int y,
            @PathVariable int x
    ) {
        String ext = LAYER_EXT.get(layer);
        if (ext == null || apiKey.isEmpty() || z < 0 || z > 20 || x < 0 || y < 0) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        String url = String.format("https://api.vworld.kr/req/wmts/1.0.0/%s/%s/%d/%d/%d.%s",
                apiKey, layer, z, y, x, ext);

        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("Referer", "https://jig-project.xyz/")
                    .header("User-Agent", "GeoPulse-GIS-Monitor/1.0")
                    .GET()
                    .build();

            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().length == 0) {
                return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
            }

            MediaType ct = "jpeg".equals(ext) ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG;
            return ResponseEntity.ok()
                    .contentType(ct)
                    .cacheControl(CacheControl.maxAge(24, TimeUnit.HOURS).cachePublic())
                    .header(HttpHeaders.VARY, "Accept-Encoding")
                    .body(resp.body());
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
    }
}
