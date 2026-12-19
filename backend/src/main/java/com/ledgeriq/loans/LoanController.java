package com.ledgeriq.loans;

import com.ledgeriq.web.ApiException;
import com.ledgeriq.web.Db;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LoanController {

    private final LoanService loans;
    private final Clock clock;

    public LoanController(LoanService loans, Clock clock) {
        this.loans = loans;
        this.clock = clock;
    }

    public record ManualPayment(BigDecimal amount, LocalDate date) {}

    @GetMapping("/api/loans")
    public LoanService.Summary summary(HttpServletRequest req) {
        long userId = Db.userId(req);
        loans.accrue(userId, LocalDate.now(clock));
        return loans.summary(userId);
    }

    /** Create or update one loan group. Send the numbers exactly as the servicer's site shows them. */
    @PostMapping("/api/loans")
    public LoanService.Loan upsert(@RequestBody LoanService.LoanInput body, HttpServletRequest req) {
        return loans.upsert(Db.userId(req), body);
    }

    /** Bulk version, e.g. all four CRI groups at once. */
    @PostMapping("/api/loans/bulk")
    public LoanService.Summary bulk(@RequestBody List<LoanService.LoanInput> body, HttpServletRequest req) {
        long userId = Db.userId(req);
        for (LoanService.LoanInput in : body) loans.upsert(userId, in);
        return loans.summary(userId);
    }

    /** A payment made outside the linked accounts (normally payments are picked up from Wintrust automatically). */
    @PostMapping("/api/loans/payments")
    public LoanService.Summary payment(@RequestBody ManualPayment body, HttpServletRequest req) {
        if (body.amount() == null || body.amount().signum() <= 0) throw ApiException.badRequest("Enter a positive amount.");
        long userId = Db.userId(req);
        loans.applyPayment(userId, body.amount(), body.date() == null ? LocalDate.now(clock) : body.date(), null);
        return loans.summary(userId);
    }

    @GetMapping("/api/loans/projection")
    public LoanMath.Projection projection(@RequestParam(defaultValue = "0") BigDecimal extra, HttpServletRequest req) {
        return loans.projection(Db.userId(req), extra);
    }
}
