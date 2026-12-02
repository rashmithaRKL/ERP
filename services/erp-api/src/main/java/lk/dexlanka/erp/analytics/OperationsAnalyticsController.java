package lk.dexlanka.erp.analytics;

import java.time.LocalDate;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/analytics")
class OperationsAnalyticsController {
    private final OperationsAnalyticsQuery analytics;

    OperationsAnalyticsController(OperationsAnalyticsQuery analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/operations")
    OperationsAnalyticsQuery.Operations operations(
            Authentication auth,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return analytics.operations(Actor.of(auth), from, to);
    }
}
