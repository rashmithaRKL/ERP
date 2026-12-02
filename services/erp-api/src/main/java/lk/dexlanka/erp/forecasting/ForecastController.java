package lk.dexlanka.erp.forecasting;

import java.time.LocalDate;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/forecasting")
class ForecastController {
    private final ForecastQuery query;

    ForecastController(ForecastQuery query) {
        this.query = query;
    }

    @GetMapping("/items/{itemId}")
    ForecastQuery.Result item(
            Authentication authentication,
            @PathVariable String itemId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(defaultValue = "4") int horizonWeeks) {
        return query.item(Actor.of(authentication), itemId, asOf, horizonWeeks);
    }
}
