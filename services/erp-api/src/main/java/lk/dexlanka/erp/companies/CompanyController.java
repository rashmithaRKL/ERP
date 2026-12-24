package lk.dexlanka.erp.companies;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** MB-28a: Administration → Companies (ADMIN). The session's company switch is {@code POST /api/auth/company}. */
@RestController
@RequestMapping("/api")
class CompanyController {
    private final CompanyService companies;
    private final CompanyQuery query;

    CompanyController(CompanyService companies, CompanyQuery query) {
        this.companies = companies;
        this.query = query;
    }

    @GetMapping("/admin/companies")
    Map<String, Object> list(Authentication a) {
        return query.list(Actor.of(a));
    }

    @GetMapping("/admin/companies/{id}")
    Map<String, Object> detail(Authentication a, @PathVariable String id) {
        return query.detail(Actor.of(a), id);
    }

    @PostMapping("/admin/companies")
    Map<String, Object> create(
            Authentication a,
            @Valid @RequestBody CompanyCommands.Create c,
            @RequestHeader("Idempotency-Key") String k) {
        return companies.create(Actor.of(a), c, k);
    }

    @PostMapping("/admin/companies/{id}")
    Map<String, Object> update(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CompanyCommands.Update c,
            @RequestHeader("Idempotency-Key") String k) {
        return companies.update(Actor.of(a), id, c, k);
    }

    @PostMapping("/admin/companies/{id}/members")
    Map<String, Object> grant(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CompanyCommands.Member c,
            @RequestHeader("Idempotency-Key") String k) {
        return companies.grant(Actor.of(a), id, c, k);
    }

    @PostMapping("/admin/companies/{id}/members/{userId}/remove")
    Map<String, Object> remove(
            Authentication a,
            @PathVariable String id,
            @PathVariable String userId,
            @RequestHeader("Idempotency-Key") String k) {
        return companies.remove(Actor.of(a), id, userId, k);
    }
}
