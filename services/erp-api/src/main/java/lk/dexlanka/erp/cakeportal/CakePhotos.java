package lk.dexlanka.erp.cakeportal;

import static lk.dexlanka.erp.platform.Store.require;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * V131 reference photos: a JPEG, PNG or WebP of at most 300 KB, recognised by its first bytes (the declared type is not
 * trusted). JPEG and PNG must open as an image of at most 8000 pixels a side (only the header is read); a WebP is
 * checked by its signature. The page shrinks a phone photo before sending it.
 */
final class CakePhotos {
    static final int MAX_BYTES = 300 * 1024;
    static final int MAX_PHOTOS = 3;
    private static final int MAX_SIDE = 8000;
    private static final Pattern DATA_URL = Pattern.compile("data:image/(jpeg|png|webp);base64,");

    private CakePhotos() {}

    record Photo(String type, byte[] bytes, Integer width, Integer height, String sha256) {}

    static Photo decode(String dataUrl) {
        var prefix = DATA_URL.matcher(dataUrl);
        require(prefix.lookingAt(), "Add photos as JPEG, PNG or WebP");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(dataUrl.substring(prefix.end()));
        } catch (IllegalArgumentException e) {
            throw unreadable();
        }
        require(bytes.length > 0, "A photo file is empty");
        require(bytes.length <= MAX_BYTES, "A photo can be at most 300 KB. Choose a smaller photo");
        String type = sniff(bytes);
        require(type != null, "A photo is not a JPEG, PNG or WebP picture");
        if (type.equals("image/webp")) return new Photo(type, bytes, null, null, sha256(bytes));
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            require(readers.hasNext(), "A photo could not be read. Choose another file");
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                require(
                        width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE,
                        "A photo can be at most " + MAX_SIDE + " pixels wide and high");
                return new Photo(type, bytes, width, height, sha256(bytes));
            } finally {
                reader.dispose();
            }
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw unreadable();
        }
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

    static String dataUrl(String type, byte[] bytes) {
        return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static org.springframework.web.server.ResponseStatusException unreadable() {
        return new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT, "A photo could not be read. Choose another file");
    }
}
