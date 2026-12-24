package lk.dexlanka.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Map;
import javax.imageio.ImageIO;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** MB-6g (V119): product photos are added, replaced and removed by item editors and read by every signed-in role. */
class ItemImagesTest extends IntegrationTestBase {
    private TestTenant tenant;
    private Actor planner;
    private String item;

    @BeforeEach
    void setUp() {
        tenant = createTenant();
        planner = createUser(tenant.id(), "PLANNER");
        item = item(tenant.id(), "CAKE-1");
    }

    private String item(String tenantId, String sku) {
        String id = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,?,?,'FINISHED_GOOD','pcs',0,0)",
                id,
                tenantId,
                sku,
                "Cake " + sku);
        return id;
    }

    private static byte[] picture(String format, int width, int height, boolean alpha) throws IOException {
        var image = new BufferedImage(width, height, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(alpha ? new Color(200, 80, 120, 128) : new Color(176, 96, 42));
        g.fillRect(0, 0, width, height);
        g.setColor(Color.WHITE);
        g.fillOval(width / 4, height / 4, width / 2, height / 2);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    private static String dataUrl(String type, byte[] bytes) {
        return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    private String path() {
        return "/api/items/" + item + "/image";
    }

    @Test
    void anEditorAddsReplacesAndRemovesAPhotoWithVersionChecks() throws Exception {
        byte[] jpeg = picture("jpeg", 900, 600, false);
        var added = json(command(planner, path(), Map.of("image", dataUrl("image/jpeg", jpeg)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.content_type").value("image/jpeg"))
                .andExpect(jsonPath("$.width").value(900)));
        assertThat(added).containsEntry("height", 600);
        query(planner, "/api/items/" + item)
                .andExpect(jsonPath("$.item.image_version").value(1));
        query(planner, "/api/items?q=CAKE-1")
                .andExpect(jsonPath("$.items[0].image_version").value(1));

        // The full photo as uploaded, and a 256-pixel square thumbnail; the current version is cached for a year.
        var full = query(planner, path() + "?v=1")
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Cache-Control", containsString("immutable")))
                .andReturn()
                .getResponse();
        assertThat(full.getContentAsByteArray()).isEqualTo(jpeg);
        var thumb = query(planner, path() + "?size=thumb&v=1")
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andReturn()
                .getResponse();
        var small = ImageIO.read(new ByteArrayInputStream(thumb.getContentAsByteArray()));
        assertThat(small.getWidth()).isEqualTo(ItemImages.THUMBNAIL);
        assertThat(small.getHeight()).isEqualTo(ItemImages.THUMBNAIL);
        String etag = thumb.getHeader("ETag");
        assertThat(etag).isNotBlank().isNotEqualTo(full.getHeader("ETag"));
        mvc.perform(get(path() + "?size=thumb").header("If-None-Match", etag).with(as(planner)))
                .andExpect(status().isNotModified());
        // An older or missing version revalidates instead of being cached.
        query(planner, path()).andExpect(header().string("Cache-Control", containsString("no-cache")));

        // A second "new" photo or a stale replace is refused; the current version replaces.
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", jpeg)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already has a photo")));
        byte[] png = picture("png", 300, 500, true);
        command(planner, path(), Map.of("image", dataUrl("image/png", png), "version", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));
        command(planner, path(), Map.of("image", dataUrl("image/png", png), "version", 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("changed since you opened")));
        // A transparent PNG keeps a PNG thumbnail.
        query(planner, path() + "?size=thumb").andExpect(header().string("Content-Type", "image/png"));

        // Removing needs the current version; the item then has no photo, and a new one gets a newer version.
        command(planner, path() + "/remove", Map.of("version", 1)).andExpect(status().isConflict());
        command(planner, path() + "/remove", Map.of("version", 2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3));
        query(planner, path()).andExpect(status().isNotFound());
        query(planner, "/api/items/" + item)
                .andExpect(jsonPath("$.item.image_version").isEmpty());
        command(planner, path() + "/remove", Map.of("version", 3)).andExpect(status().isConflict());
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", jpeg)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(4));

        // Audited on the item, and a photo is item setup: it never locks the SKU.
        assertThat(rows(
                        "SELECT action FROM audit_events WHERE tenant_id=? AND reference='CAKE-1' ORDER BY created_at,id",
                        tenant.id()))
                .extracting(r -> r.get("action"))
                .containsExactly("ITEM_IMAGE_ADDED", "ITEM_IMAGE_REPLACED", "ITEM_IMAGE_REMOVED", "ITEM_IMAGE_ADDED");
        assertThat(s.db().queryForObject("SELECT item_is_referenced(?,?)", Boolean.class, tenant.id(), item))
                .isFalse();
    }

    @Test
    void onlyPhotosWithinTheCapAndOfAKnownTypeAreAccepted() throws Exception {
        // Text and GIF files, whatever type they claim, and an unreadable JPEG are refused.
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", "hello, not a photo".getBytes())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("not a JPEG, PNG or WebP")));
        command(planner, path(), Map.of("image", dataUrl("image/png", picture("gif", 40, 40, false))))
                .andExpect(status().isConflict());
        byte[] broken = new byte[2000];
        broken[0] = (byte) 0xff;
        broken[1] = (byte) 0xd8;
        broken[2] = (byte) 0xff;
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", broken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("could not be read")));
        command(planner, path(), Map.of("image", "data:image/gif;base64,R0lGODlh"))
                .andExpect(status().isConflict());

        // Over 300 KB: refused by the service just above the cap, by validation well above it.
        byte[] large = new byte[307203];
        System.arraycopy(picture("jpeg", 20, 20, false), 0, large, 0, 3);
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", large)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("at most 300 KB")));
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", new byte[400 * 1024])))
                .andExpect(status().isBadRequest());
        assertThat(count("SELECT count(*) FROM item_images WHERE tenant_id=?", tenant.id()))
                .isZero();

        // A PNG declared as JPEG is stored as what its bytes are; a WebP is kept as uploaded and is its own thumbnail.
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", picture("png", 64, 64, false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content_type").value("image/png"));
        byte[] webp = "RIFF\u0024\u0000\u0000\u0000WEBPVP8 demo".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        command(planner, path(), Map.of("image", dataUrl("image/webp", webp), "version", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content_type").value("image/webp"));
        var thumb = query(planner, path() + "?size=thumb")
                .andExpect(header().string("Content-Type", "image/webp"))
                .andReturn()
                .getResponse();
        assertThat(thumb.getContentAsByteArray()).isEqualTo(webp);
        query(planner, path() + "?size=huge").andExpect(status().isConflict());
    }

    @Test
    void readersSeeThePhotoButOnlyEditorsOfThisWorkspaceChangeIt() throws Exception {
        command(planner, path(), Map.of("image", dataUrl("image/jpeg", picture("jpeg", 300, 300, false))))
                .andExpect(status().isOk());

        // The till's cashier and every other role read it; only PLANNER (and ADMIN) change it.
        for (String role : new String[] {"CASHIER", "VIEWER", "WAREHOUSE", "SALES", "FINANCE"}) {
            var reader = createUser(tenant.id(), role);
            query(reader, path() + "?size=thumb").andExpect(status().isOk());
            command(reader, path() + "/remove", Map.of("version", 1)).andExpect(status().isForbidden());
            command(reader, path(), Map.of("image", dataUrl("image/jpeg", picture("jpeg", 50, 50, false))))
                    .andExpect(status().isForbidden());
        }
        var admin = createUser(tenant.id(), "ADMIN");
        command(admin, path(), Map.of("image", dataUrl("image/jpeg", picture("jpeg", 80, 80, false)), "version", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));

        // Another workspace sees no photo and cannot change it, even with the right version.
        var other = createTenant();
        var otherPlanner = createUser(other.id(), "PLANNER");
        var otherCashier = createUser(other.id(), "CASHIER");
        query(otherPlanner, path()).andExpect(status().isNotFound());
        query(otherCashier, path() + "?size=thumb").andExpect(status().isNotFound());
        command(otherPlanner, path(), Map.of("image", dataUrl("image/jpeg", picture("jpeg", 50, 50, false))))
                .andExpect(status().isNotFound());
        command(otherPlanner, path() + "/remove", Map.of("version", 2)).andExpect(status().isNotFound());
        assertThat(row("SELECT version FROM item_images WHERE tenant_id=? AND item_id=?", tenant.id(), item))
                .containsEntry("version", 2);
        assertThat(count("SELECT count(*) FROM item_images WHERE tenant_id=?", other.id()))
                .isZero();
    }
}
