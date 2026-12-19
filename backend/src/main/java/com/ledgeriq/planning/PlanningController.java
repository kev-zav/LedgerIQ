package com.ledgeriq.planning;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PlanningController {

    private final PlanningService planning;

    public PlanningController(PlanningService planning) {
        this.planning = planning;
    }

    @GetMapping("/api/dashboard")
    public PlanningService.Dashboard dashboard(HttpServletRequest req) {
        return planning.dashboard(Db.userId(req));
    }

    @GetMapping("/api/forecast")
    public PlanningService.ForecastView forecast(@RequestParam(required = false) Long accountId,
                                                 @RequestParam(defaultValue = "60") int days, HttpServletRequest req) {
        return planning.forecast(Db.userId(req), accountId, Math.min(Math.max(days, 7), 180));
    }

    @GetMapping("/api/recurring")
    public List<PlanningService.Recurring> recurring(HttpServletRequest req) {
        return planning.recurring(Db.userId(req));
    }

    @PostMapping("/api/recurring/detect")
    public Map<String, Integer> detect(HttpServletRequest req) {
        return Map.of("created", planning.detectRecurring(Db.userId(req)));
    }

    @PatchMapping("/api/recurring/{id}")
    public List<PlanningService.Recurring> setStatus(@PathVariable long id, @RequestBody Map<String, String> body,
                                                     HttpServletRequest req) {
        String status = body.get("status");
        if (!Set.of("ACTIVE", "IGNORED").contains(status)) throw ApiException.badRequest("Status must be ACTIVE or IGNORED.");
        long userId = Db.userId(req);
        planning.setRecurringStatus(userId, id, status);
        return planning.recurring(userId);
    }

    @GetMapping("/api/alerts")
    public List<PlanningService.Alert> alerts(HttpServletRequest req) {
        return planning.alerts(Db.userId(req));
    }

    @PostMapping("/api/alerts/{id}/dismiss")
    public List<PlanningService.Alert> dismiss(@PathVariable long id, HttpServletRequest req) {
        long userId = Db.userId(req);
        planning.dismissAlert(userId, id);
        return planning.alerts(userId);
    }
}
