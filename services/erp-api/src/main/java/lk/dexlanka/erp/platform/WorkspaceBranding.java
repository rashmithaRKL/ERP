package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.require;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores a workspace accent and a small raster logo. All reads are scoped by the authenticated workspace or operator. */
@Service
public class WorkspaceBranding {
    private static final String PNG = "data:image/png;base64,";
    private static final String JPEG = "data:image/jpeg;base64,";
    private static final int MAX_BYTES = 192 * 1024;
    private static final int MAX_SIDE = 1024;

    public record Appearance(
            @Pattern(regexp = "#[0-9a-fA-F]{6}") String accentColor,
            @Size(max = 262170) String logo) {}

    private final Store store;
    private final PlatformAudit audit;

    WorkspaceBranding(Store store, PlatformAudit audit) {
        this.store = store;
        this.audit = audit;
    }

    public Appearance read(String tenant) {
        var row = store.one("SELECT brand_color,brand_logo FROM tenants WHERE id=?", tenant);
        return new Appearance((String) row.get("brand_color"), (String) row.get("brand_logo"));
    }

    @Transactional
    public Map<String, Object> save(Actor actor, Appearance appearance, String key) {
        actor.allow("ADMIN");
        return store.once(actor, key, "workspace-branding", appearance, () -> {
            update(actor.tenant(), appearance);
            store.audit(actor, "WORKSPACE_BRANDING_CHANGED", actor.tenant(), "Updated workspace appearance");
            return Map.of("saved", true);
        });
    }

    @Transactional
    public Map<String, Object> save(Operator operator, @WorkspaceId String tenant, Appearance appearance, String key) {
        return store.once(operator, key, "workspace-branding:" + tenant, appearance, () -> {
            update(tenant, appearance);
            audit.log(operator, "WORKSPACE_BRANDING_CHANGED", tenant, tenant, "Updated workspace appearance");
            return Map.of("saved", true);
        });
    }

    private void update(String tenant, Appearance appearance) {
        String accent = appearance.accentColor();
        String logo = appearance.logo();
        require(accent == null || accent.matches("#[0-9a-fA-F]{6}"), "Use a six-digit hex accent color");
        require(logo == null || validLogo(logo), "Use a PNG or JPEG logo up to 192 KB and 1024 × 1024 pixels");
        store.one("SELECT id FROM tenants WHERE id=? FOR UPDATE", tenant);
        store.db()
                .update(
                        "UPDATE tenants SET brand_color=?,brand_logo=? WHERE id=?",
                        accent == null ? null : accent.toLowerCase(Locale.ROOT),
                        logo,
                        tenant);
    }

    private static boolean validLogo(String logo) {
        String prefix = logo.startsWith(PNG) ? PNG : JPEG;
        if (!logo.startsWith(prefix)) return false;
        try {
            byte[] bytes = Base64.getDecoder().decode(logo.substring(prefix.length()));
            if (bytes.length > MAX_BYTES) return false;
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) return false;
                var reader = readers.next();
                try {
                    if (!reader.getFormatName().equalsIgnoreCase(prefix.equals(PNG) ? "png" : "jpeg")) return false;
                    reader.setInput(input);
                    return reader.getWidth(0) <= MAX_SIDE && reader.getHeight(0) <= MAX_SIDE && reader.read(0) != null;
                } finally {
                    reader.dispose();
                }
            }
        } catch (IllegalArgumentException | IOException e) {
            return false;
        }
    }
}
