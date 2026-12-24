package lk.dexlanka.erp.catalog;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** MB-6g (V119) product photos: add, replace and remove need PLANNER; every signed-in role reads them. */
@RestController
@RequestMapping("/api")
class ItemImageController {
    private final ItemImages images;

    ItemImageController(ItemImages images) {
        this.images = images;
    }

    @GetMapping("/items/{id}/image")
    ResponseEntity<byte[]> image(
            Authentication a,
            @PathVariable String id,
            @RequestParam(defaultValue = "full") String size,
            @RequestParam(required = false) String v,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch) {
        return images.read(Actor.of(a), id, size, v, ifNoneMatch);
    }

    @PostMapping("/items/{id}/image")
    Map<String, Object> upload(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ItemImages.Upload c,
            @RequestHeader("Idempotency-Key") String k) {
        return images.upload(Actor.of(a), id, c, k);
    }

    @PostMapping("/items/{id}/image/remove")
    Map<String, Object> remove(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody ItemImages.Remove c,
            @RequestHeader("Idempotency-Key") String k) {
        return images.remove(Actor.of(a), id, c, k);
    }
}
