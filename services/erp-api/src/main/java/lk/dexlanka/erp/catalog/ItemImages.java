package lk.dexlanka.erp.catalog;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * MB-6g (interim, V119): one product photo per item, kept in {@code item_images} until the MB-4a file store exists. A
 * photo is a JPEG, PNG or WebP of at most 300 KB, recognised by its first bytes (the declared type is not trusted), with
 * a square thumbnail of {@value #THUMBNAIL} pixels for the till's product tiles (JPEG and PNG; a WebP serves as its own
 * thumbnail, as the JDK cannot decode it). Changes need PLANNER (or ADMIN) and the version the editor last saw; every
 * signed-in role, the CASHIER included, may read the bytes.
 */
@Service
public class ItemImages {
    static final int MAX_BYTES = 300 * 1024;
    static final int THUMBNAIL = 256;
    private static final int MAX_SIDE = 8000;
    private static final Pattern DATA_URL = Pattern.compile("data:image/(jpeg|png|webp);base64,");

    /** {@code image} is a data URL; {@code version} is the photo being replaced (null when the item has none). */
    public record Upload(
            @NotBlank @Size(max = 409700) String image,
            @Positive Integer version) {}

    public record Remove(@NotNull @Positive Integer version) {}

    private record Decoded(String type, byte[] bytes, Integer width, Integer height, String thumbType, byte[] thumb) {}

    private final Store s;

    ItemImages(Store s) {
        this.s = s;
    }

    @Transactional
    public Map<String, Object> upload(Actor a, String itemId, Upload c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-image:" + itemId, c, () -> {
            var item = s.one("SELECT id,sku FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
            var current = current(a, itemId);
            boolean present = current != null && current.get("content_type") != null;
            if (c.version() == null) require(!present, "This item already has a photo. Reload it to replace the photo");
            else
                require(
                        present && c.version() == ((Number) current.get("version")).intValue(),
                        "The photo changed since you opened this item. Reload it and try again");
            var photo = decode(c.image());
            String sha = sha256(photo.bytes());
            int version = current == null ? 1 : ((Number) current.get("version")).intValue() + 1;
            s.db().update(
                            """
                    INSERT INTO item_images(tenant_id,item_id,version,content_type,image,thumbnail_type,thumbnail,width,height,
                        sha256,created_by,updated_by)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT (tenant_id,item_id) DO UPDATE SET version=EXCLUDED.version,
                        content_type=EXCLUDED.content_type,image=EXCLUDED.image,thumbnail_type=EXCLUDED.thumbnail_type,
                        thumbnail=EXCLUDED.thumbnail,width=EXCLUDED.width,height=EXCLUDED.height,sha256=EXCLUDED.sha256,
                        updated_by=EXCLUDED.updated_by,updated_at=now()
                    """,
                            a.tenant(),
                            itemId,
                            version,
                            photo.type(),
                            photo.bytes(),
                            photo.thumbType(),
                            photo.thumb(),
                            photo.width(),
                            photo.height(),
                            sha,
                            a.id(),
                            a.id());
            var after = Store.values(
                    "version", version, "content_type", photo.type(), "bytes", photo.bytes().length, "sha256", sha);
            String size = " (" + photo.type() + ", " + Math.max(1, Math.round(photo.bytes().length / 1024.0)) + " KB)";
            if (present)
                s.audit(
                        a,
                        "ITEM_IMAGE_REPLACED",
                        str(item, "sku"),
                        "Photo replaced" + size,
                        "ITEM",
                        itemId,
                        before(current),
                        after);
            else s.audit(a, "ITEM_IMAGE_ADDED", str(item, "sku"), "Photo added" + size, "ITEM", itemId, null, after);
            var out = new LinkedHashMap<String, Object>();
            out.put("item_id", itemId);
            out.put("version", version);
            out.put("content_type", photo.type());
            out.put("bytes", photo.bytes().length);
            out.put("width", photo.width());
            out.put("height", photo.height());
            return out;
        });
    }

    @Transactional
    public Map<String, Object> remove(Actor a, String itemId, Remove c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "remove-item-image:" + itemId, c, () -> {
            var item = s.one("SELECT id,sku FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
            var current = current(a, itemId);
            require(current != null && current.get("content_type") != null, "This item has no photo to remove");
            require(
                    c.version() == ((Number) current.get("version")).intValue(),
                    "The photo changed since you opened this item. Reload it and try again");
            int version = c.version() + 1;
            s.db().update("""
                    UPDATE item_images SET version=?,content_type=NULL,image=NULL,thumbnail_type=NULL,thumbnail=NULL,
                        width=NULL,height=NULL,sha256=NULL,updated_by=?,updated_at=now()
                    WHERE tenant_id=? AND item_id=?""", version, a.id(), a.tenant(), itemId);
            s.audit(
                    a,
                    "ITEM_IMAGE_REMOVED",
                    str(item, "sku"),
                    "Photo removed",
                    "ITEM",
                    itemId,
                    before(current),
                    Store.values("version", version));
            return Map.of("item_id", itemId, "version", version, "status", "REMOVED");
        });
    }

    /**
     * The photo ({@code size=full}) or its square thumbnail ({@code size=thumb}). A request naming the current version
     * ({@code v}) may be cached for a year, as a new photo always gets a new version; any other request revalidates by
     * ETag.
     */
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> read(Actor a, String itemId, String size, String v, String ifNoneMatch) {
        require("full".equals(size) || "thumb".equals(size), "Choose size full or thumb");
        boolean thumb = "thumb".equals(size);
        var rows = s.list(
                "SELECT version,sha256 FROM item_images WHERE tenant_id=? AND item_id=? AND image IS NOT NULL",
                a.tenant(),
                itemId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This item has no photo");
        var meta = rows.getFirst();
        String version = String.valueOf(meta.get("version"));
        String etag = "\"" + str(meta, "sha256").substring(0, 32) + (thumb ? "-t" : "") + "\"";
        var cache = version.equals(v)
                ? CacheControl.maxAge(365, TimeUnit.DAYS).cachePrivate().immutable()
                : CacheControl.noCache().cachePrivate();
        if (ifNoneMatch != null
                && (ifNoneMatch.trim().equals("*")
                        || Arrays.stream(ifNoneMatch.split(",")).anyMatch(t -> etagMatches(t, etag)))) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(etag)
                    .cacheControl(cache)
                    .build();
        }
        var photo = s.one(
                thumb
                        ? "SELECT thumbnail_type AS type,thumbnail AS bytes FROM item_images WHERE tenant_id=? AND item_id=?"
                        : "SELECT content_type AS type,image AS bytes FROM item_images WHERE tenant_id=? AND item_id=?",
                a.tenant(),
                itemId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(str(photo, "type")))
                .eTag(etag)
                .cacheControl(cache)
                .header("Content-Disposition", "inline")
                .body((byte[]) photo.get("bytes"));
    }

    private static boolean etagMatches(String candidate, String etag) {
        String t = candidate.trim();
        if (t.startsWith("W/")) t = t.substring(2);
        return t.equals(etag);
    }

    private Map<String, Object> current(Actor a, String itemId) {
        var rows = s.list(
                "SELECT version,content_type,octet_length(image) AS bytes,sha256 FROM item_images WHERE tenant_id=? AND item_id=? FOR UPDATE",
                a.tenant(),
                itemId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static Map<String, Object> before(Map<String, Object> current) {
        return Store.values(
                "version",
                current.get("version"),
                "content_type",
                current.get("content_type"),
                "bytes",
                current.get("bytes"),
                "sha256",
                current.get("sha256"));
    }

    /** The checked photo and its thumbnail; refuses anything but a readable JPEG, PNG or WebP within the cap. */
    static Decoded decode(String dataUrl) {
        var prefix = DATA_URL.matcher(dataUrl);
        require(prefix.lookingAt(), "Choose a JPEG, PNG or WebP photo");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(dataUrl.substring(prefix.end()));
        } catch (IllegalArgumentException e) {
            throw unreadable();
        }
        require(bytes.length > 0, "The photo file is empty");
        require(bytes.length <= MAX_BYTES, "A product photo can be at most 300 KB. Choose a smaller photo");
        String type = sniff(bytes);
        require(type != null, "This file is not a JPEG, PNG or WebP photo");
        if (type.equals("image/webp")) return new Decoded(type, bytes, null, null, type, bytes);
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            require(readers.hasNext(), "The photo could not be read. Choose another file");
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                require(
                        width <= MAX_SIDE && height <= MAX_SIDE,
                        "A product photo can be at most " + MAX_SIDE + " pixels wide and high");
                var param = reader.getDefaultReadParam();
                // Decode at no more than twice the thumbnail: memory stays small whatever the photo's resolution.
                int step = Math.max(1, Math.min(width, height) / (THUMBNAIL * 2));
                param.setSourceSubsampling(step, step, 0, 0);
                BufferedImage picture = reader.read(0, param);
                require(picture != null, "The photo could not be read. Choose another file");
                var thumb = thumbnail(picture);
                boolean png = picture.getColorModel().hasAlpha();
                byte[] encoded = png ? png(thumb) : jpeg(thumb);
                // A tiny original is its own thumbnail when re-encoding would not make it smaller.
                if (encoded.length >= bytes.length) return new Decoded(type, bytes, width, height, type, bytes);
                return new Decoded(type, bytes, width, height, png ? "image/png" : "image/jpeg", encoded);
            } finally {
                reader.dispose();
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw unreadable();
        }
    }

    private static ResponseStatusException unreadable() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "The photo could not be read. Choose another file");
    }

    /** The type the first bytes name: JPEG (FF D8 FF), PNG (89 'PNG' CR LF 1A LF) or WebP ('RIFF' size 'WEBP'). */
    static String sniff(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff)
            return "image/jpeg";
        if (b.length >= 8
                && Arrays.equals(Arrays.copyOf(b, 8), new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a}))
            return "image/png";
        if (b.length >= 12
                && b[0] == 'R'
                && b[1] == 'I'
                && b[2] == 'F'
                && b[3] == 'F'
                && b[8] == 'W'
                && b[9] == 'E'
                && b[10] == 'B'
                && b[11] == 'P') return "image/webp";
        return null;
    }

    /** The centred square of the picture, scaled down to at most {@value #THUMBNAIL} pixels. */
    private static BufferedImage thumbnail(BufferedImage picture) {
        int side = Math.min(picture.getWidth(), picture.getHeight());
        int x = (picture.getWidth() - side) / 2;
        int y = (picture.getHeight() - side) / 2;
        int target = Math.min(THUMBNAIL, side);
        boolean alpha = picture.getColorModel().hasAlpha();
        var out = new BufferedImage(target, target, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(picture, 0, 0, target, target, x, y, x + side, y + side, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static byte[] jpeg(BufferedImage image) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            var param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.85f);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
