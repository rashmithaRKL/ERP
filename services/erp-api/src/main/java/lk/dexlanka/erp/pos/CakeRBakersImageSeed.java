package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemImages;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * MB-6g (V119): sample product photos for the CakeRBakers demo client, uploaded by its owner through the real photo
 * command after {@link CakeRBakersDemoSeed} (also into a demo database where the client was seeded before photos
 * existed). Each photo is keyed {@code demo-cakerbakers-images-<SKU>} and added once: a product that already has a photo,
 * or whose photo the owner removed, is left alone. The files and their free licences are listed in
 * {@code resources/demo/cakerbakers/CREDITS.md}; products without one keep the initials tile.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1201)
public class CakeRBakersImageSeed implements ApplicationRunner {
    static final String KEY = "demo-cakerbakers-images";
    private static final String FOLDER = "demo/cakerbakers/";
    private static final Logger log = LoggerFactory.getLogger(CakeRBakersImageSeed.class);

    /** SKU to photo file. */
    static final Map<String, String> PHOTOS = photos();

    private final Store s;
    private final ItemImages images;
    private final boolean demo;

    CakeRBakersImageSeed(Store s, ItemImages images, @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.images = images;
        this.demo = demo;
    }

    private static Map<String, String> photos() {
        var m = new LinkedHashMap<String, String>();
        return m;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo) return;
        var rows = s.list("""
                SELECT u.id,u.tenant_id,u.email,u.name,u.role FROM users u JOIN tenants t ON t.id=u.tenant_id
                WHERE lower(u.email)=? AND t.name=? AND t.demo AND u.active""", DemoAccounts.CLIENT_OWNER_EMAIL, DemoAccounts.CLIENT);
        if (rows.size() != 1) return;
        var u = rows.getFirst();
        add(new Actor(str(u, "id"), str(u, "tenant_id"), str(u, "email"), str(u, "name"), str(u, "role")));
    }

    /** Uploads every missing sample photo as {@code owner}; returns how many were added. */
    int add(Actor owner) {
        int added = 0;
        for (var photo : PHOTOS.entrySet()) {
            String sku = photo.getKey();
            String key = KEY + "-" + sku;
            var item = s.list(
                    "SELECT i.id,(SELECT x.version FROM item_images x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id) AS version"
                            + " FROM items i WHERE i.tenant_id=? AND i.sku=?",
                    owner.tenant(),
                    sku);
            if (item.isEmpty() || item.getFirst().get("version") != null) continue;
            if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key=?", owner.tenant(), key)
                    .isEmpty()) continue;
            try {
                images.upload(
                        owner, str(item.getFirst(), "id"), new ItemImages.Upload(dataUrl(photo.getValue()), null), key);
                added++;
            } catch (IOException | RuntimeException e) {
                log.warn("CakeRBakers sample photo for {} was not added: {}", sku, e.getMessage());
            }
        }
        if (added > 0) log.info("Added {} CakeRBakers sample product photos", added);
        return added;
    }

    private static String dataUrl(String file) throws IOException {
        try (InputStream in = new ClassPathResource(FOLDER + file).getInputStream()) {
            String type = file.endsWith(".png") ? "image/png" : "image/jpeg";
            return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(in.readAllBytes());
        }
    }
}
